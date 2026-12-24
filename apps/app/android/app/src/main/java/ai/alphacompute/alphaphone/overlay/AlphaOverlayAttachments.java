package ai.alphacompute.alphaphone.overlay;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.webkit.MimeTypeMap;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Attachment validation, normalization, serialization, and in-process picker handoff
 * matching apps/app/src/assistant/attachments.vibe and spec/app/assistant/attachments.md.
 */
final class AlphaOverlayAttachments {
    static final int MAX_ATTACHMENTS = 4;
    static final int MAX_IMAGE_DIM_PX = 2048;
    static final int IMAGE_INTAKE_MAX_BYTES = 20 * 1024 * 1024;
    static final int IMAGE_BASE64_CAP = 5 * 1024 * 1024;
    static final int FILE_BASE64_CAP = 15 * 1024 * 1024;
    static final int BATCH_BASE64_CAP = 15 * 1024 * 1024;
    static final int MAX_NAME_CHARS = 255;

    private static final int DOC_RAW_MAX_BYTES = (FILE_BASE64_CAP / 4) * 3;
    private static final int[] IMAGE_MAX_EDGES = { 2048, 1600, 1280, 1024 };
    private static final int[] JPEG_QUALITIES = { 85, 72, 60 };

    static final Set<String> SUPPORTED_IMAGE_MIMES = Set.of(
        "image/jpeg",
        "image/png",
        "image/gif",
        "image/webp",
        "image/heic",
        "image/tiff",
        "image/svg+xml"
    );

    static final Set<String> SUPPORTED_DOCUMENT_MIMES = Set.of(
        "application/pdf",
        "text/plain",
        "text/csv",
        "text/markdown",
        "application/json"
    );

    static final String[] PICKER_DOCUMENT_MIMES = {
        "application/pdf",
        "text/plain",
        "text/csv",
        "text/markdown",
        "application/json",
        "image/jpeg",
        "image/png",
        "image/gif",
        "image/webp"
    };

    record AttachmentItem(
        String id,
        String name,
        String mimeType,
        String base64Data,
        boolean isImage
    ) {
        int base64Length() {
            return base64Data == null ? 0 : base64Data.length();
        }
    }

    record PickerSession(
        String token,
        int maxItems,
        Consumer<List<AttachmentItem>> onComplete
    ) {}

    private static final AtomicReference<PickerSession> ACTIVE_SESSION = new AtomicReference<>();

    private AlphaOverlayAttachments() {}

    static String registerPickerSession(int maxItems, Consumer<List<AttachmentItem>> onComplete) {
        String token = UUID.randomUUID().toString();
        int clamped = Math.max(1, Math.min(MAX_ATTACHMENTS, maxItems));
        PickerSession prev = ACTIVE_SESSION.getAndSet(new PickerSession(token, clamped, onComplete));
        if (prev != null && prev.onComplete() != null) {
            prev.onComplete().accept(List.of());
        }
        return token;
    }

    static PickerSession peekPickerSession(String token) {
        if (token == null || token.isBlank()) return null;
        PickerSession current = ACTIVE_SESSION.get();
        return current != null && token.equals(current.token()) ? current : null;
    }

    static void completePickerSession(String token, List<AttachmentItem> items) {
        if (token == null || token.isBlank()) return;
        PickerSession current = ACTIVE_SESSION.get();
        if (current != null && token.equals(current.token()) && ACTIVE_SESSION.compareAndSet(current, null)) {
            if (current.onComplete() != null) {
                current.onComplete().accept(items == null ? List.of() : List.copyOf(items));
            }
        }
    }

    static void clearPickerSession() {
        ACTIVE_SESSION.set(null);
    }

    static boolean isImageMimeType(String mimeType) {
        if (mimeType == null) return false;
        String lower = mimeType.trim().toLowerCase(Locale.ROOT);
        return SUPPORTED_IMAGE_MIMES.contains(lower);
    }

    static boolean isDocumentMimeType(String mimeType) {
        if (mimeType == null) return false;
        String lower = mimeType.trim().toLowerCase(Locale.ROOT);
        return SUPPORTED_DOCUMENT_MIMES.contains(lower);
    }

    static boolean isSupportedMimeType(String mimeType) {
        return isImageMimeType(mimeType) || isDocumentMimeType(mimeType);
    }

    static int totalBase64Bytes(List<AttachmentItem> items) {
        if (items == null || items.isEmpty()) return 0;
        int total = 0;
        for (AttachmentItem item : items) {
            if (item != null) total += item.base64Length();
        }
        return total;
    }

    static boolean canAddToBatch(List<AttachmentItem> existing, AttachmentItem candidate) {
        if (candidate == null || candidate.base64Data() == null || candidate.base64Data().isEmpty()) return false;
        if (!isSupportedMimeType(candidate.mimeType())) return false;
        int cap = candidate.isImage() ? IMAGE_BASE64_CAP : FILE_BASE64_CAP;
        if (candidate.base64Length() > cap) return false;
        int count = existing == null ? 0 : existing.size();
        if (count >= MAX_ATTACHMENTS) return false;
        if (existing != null) {
            for (AttachmentItem item : existing) {
                if (item != null && candidate.id().equals(item.id())) return false;
            }
        }
        return totalBase64Bytes(existing) + candidate.base64Length() <= BATCH_BASE64_CAP;
    }

    static AttachmentItem fromJpegBytes(byte[] jpegBytes, String rawName) {
        if (jpegBytes == null || jpegBytes.length == 0 || jpegBytes.length > IMAGE_INTAKE_MAX_BYTES) return null;
        String name = sanitizeName(rawName, "screenshot.jpg", true);
        byte[] fitted = normalizeImageBytes(jpegBytes, "image/jpeg");
        if (fitted == null || fitted.length == 0) return null;
        String encoded = Base64.encodeToString(fitted, Base64.NO_WRAP);
        if (encoded == null || encoded.isEmpty() || encoded.length() > IMAGE_BASE64_CAP) return null;
        return new AttachmentItem("att-" + UUID.randomUUID(), name, "image/jpeg", encoded, true);
    }

    static AttachmentItem fromDocumentBytes(byte[] rawBytes, String rawName, String mimeType) {
        if (rawBytes == null || rawBytes.length == 0 || rawBytes.length > DOC_RAW_MAX_BYTES) return null;
        String normalizedMime = mimeType == null ? "" : mimeType.trim().toLowerCase(Locale.ROOT);
        if (!isDocumentMimeType(normalizedMime)) return null;
        String encoded = Base64.encodeToString(rawBytes, Base64.NO_WRAP);
        if (encoded == null || encoded.isEmpty() || encoded.length() > FILE_BASE64_CAP) return null;
        String name = sanitizeName(rawName, "document", false);
        return new AttachmentItem("att-" + UUID.randomUUID(), name, normalizedMime, encoded, false);
    }

    static AttachmentItem fromUri(Context context, Uri uri, String fallbackName) {
        if (context == null || uri == null) return null;
        ContentResolver resolver = context.getContentResolver();
        String displayName = resolveDisplayName(resolver, uri, fallbackName);
        String mimeType = resolveMimeType(resolver, uri, displayName);
        if (!isSupportedMimeType(mimeType)) return null;

        boolean image = isImageMimeType(mimeType);
        int maxRawBytes = image ? IMAGE_INTAKE_MAX_BYTES : DOC_RAW_MAX_BYTES;
        byte[] rawBytes = readBoundedBytes(resolver, uri, maxRawBytes);
        if (rawBytes == null || rawBytes.length == 0) return null;

        if (image) {
            byte[] normalized = normalizeImageBytes(rawBytes, mimeType);
            if (normalized == null || normalized.length == 0) return null;
            boolean convertedToJpeg = normalized != rawBytes;
            String outMime = convertedToJpeg ? "image/jpeg" : mimeType;
            String outName = sanitizeName(displayName, convertedToJpeg ? "photo.jpg" : "photo", convertedToJpeg);
            String encoded = Base64.encodeToString(normalized, Base64.NO_WRAP);
            if (encoded == null || encoded.isEmpty() || encoded.length() > IMAGE_BASE64_CAP) return null;
            return new AttachmentItem("att-" + UUID.randomUUID(), outName, outMime, encoded, true);
        }
        return fromDocumentBytes(rawBytes, displayName, mimeType);
    }

    static byte[] normalizeImageBytes(byte[] rawBytes, String mimeType) {
        if (rawBytes == null || rawBytes.length == 0 || rawBytes.length > IMAGE_INTAKE_MAX_BYTES) return null;
        String lower = mimeType == null ? "" : mimeType.trim().toLowerCase(Locale.ROOT);
        boolean directlyAcceptable = ("image/jpeg".equals(lower) || "image/png".equals(lower)
            || "image/gif".equals(lower) || "image/webp".equals(lower));
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try {
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, bounds);
        } catch (RuntimeException ignored) {
            return directlyAcceptable && estimateBase64Size(rawBytes.length) <= IMAGE_BASE64_CAP ? rawBytes : null;
        }
        int width = bounds.outWidth;
        int height = bounds.outHeight;
        if (width <= 0 || height <= 0) {
            return directlyAcceptable && estimateBase64Size(rawBytes.length) <= IMAGE_BASE64_CAP ? rawBytes : null;
        }
        if (directlyAcceptable && width <= MAX_IMAGE_DIM_PX && height <= MAX_IMAGE_DIM_PX
            && estimateBase64Size(rawBytes.length) <= IMAGE_BASE64_CAP) {
            return rawBytes;
        }

        int sampleSize = computeInSampleSize(width, height, MAX_IMAGE_DIM_PX);
        Bitmap decoded = null;
        try {
            decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(rawBytes)), (decoder, info, source) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                decoder.setTargetSampleSize(sampleSize);
            });
            for (int maxEdge : IMAGE_MAX_EDGES) {
                Bitmap candidate = scaleToMaxEdge(decoded, maxEdge);
                try {
                    for (int quality : JPEG_QUALITIES) {
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        if (!candidate.compress(Bitmap.CompressFormat.JPEG, quality, out)) continue;
                        byte[] compressed = out.toByteArray();
                        if (compressed.length > 0 && estimateBase64Size(compressed.length) <= IMAGE_BASE64_CAP) {
                            return compressed;
                        }
                    }
                } finally {
                    if (candidate != decoded) {
                        candidate.recycle();
                    }
                }
            }
            return null;
        } catch (IOException undecodable) {
            return directlyAcceptable && estimateBase64Size(rawBytes.length) <= IMAGE_BASE64_CAP ? rawBytes : null;
        } catch (RuntimeException | OutOfMemoryError failed) {
            return null;
        } finally {
            if (decoded != null) decoded.recycle();
        }
    }

    static JSONArray toTurnImagesJson(List<AttachmentItem> items) throws JSONException {
        JSONArray array = new JSONArray();
        if (items == null || items.isEmpty()) return array;
        int count = 0;
        for (AttachmentItem item : items) {
            if (item == null || item.base64Data() == null || item.base64Data().isEmpty()) continue;
            if (count >= MAX_ATTACHMENTS) break;
            array.put(new JSONObject()
                .put("data", item.base64Data())
                .put("mimeType", item.mimeType())
                .put("name", item.name()));
            count++;
        }
        return array;
    }

    static int estimateBase64Size(int rawBytes) {
        if (rawBytes <= 0) return 0;
        return ((rawBytes + 2) / 3) * 4;
    }

    static int computeInSampleSize(int width, int height, int maxEdge) {
        int sample = 1;
        int longest = Math.max(width, height);
        while (longest / (sample * 2) >= maxEdge) {
            sample *= 2;
        }
        return Math.max(1, sample);
    }

    private static Bitmap scaleToMaxEdge(Bitmap source, int maxEdge) {
        int w = source.getWidth();
        int h = source.getHeight();
        int longest = Math.max(w, h);
        if (longest <= maxEdge || w <= 0 || h <= 0) return source;
        float ratio = maxEdge / (float) longest;
        int dstW = Math.max(1, Math.round(w * ratio));
        int dstH = Math.max(1, Math.round(h * ratio));
        return Bitmap.createScaledBitmap(source, dstW, dstH, true);
    }

    private static byte[] readBoundedBytes(ContentResolver resolver, Uri uri, int maxBytes) {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) return null;
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException | RuntimeException failed) {
            return null;
        }
    }

    private static String resolveDisplayName(ContentResolver resolver, Uri uri, String fallbackName) {
        try (Cursor cursor = resolver.query(uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isBlank()) return name.trim();
            }
        } catch (RuntimeException ignored) {
        }
        String lastSegment = uri.getLastPathSegment();
        if (lastSegment != null && !lastSegment.isBlank()) {
            int slash = lastSegment.lastIndexOf('/');
            String tail = slash >= 0 && slash + 1 < lastSegment.length() ? lastSegment.substring(slash + 1) : lastSegment;
            if (!tail.isBlank()) return tail.trim();
        }
        return fallbackName == null || fallbackName.isBlank() ? "attachment" : fallbackName.trim();
    }

    private static String resolveMimeType(ContentResolver resolver, Uri uri, String displayName) {
        try {
            String direct = resolver.getType(uri);
            if (direct != null && !direct.isBlank()) {
                String lower = direct.trim().toLowerCase(Locale.ROOT);
                if (isSupportedMimeType(lower)) return lower;
            }
        } catch (RuntimeException ignored) {
        }
        if (displayName != null) {
            int dot = displayName.lastIndexOf('.');
            if (dot >= 0 && dot + 1 < displayName.length()) {
                String ext = displayName.substring(dot + 1).toLowerCase(Locale.ROOT);
                switch (ext) {
                    case "jpg", "jpeg" -> { return "image/jpeg"; }
                    case "png" -> { return "image/png"; }
                    case "gif" -> { return "image/gif"; }
                    case "webp" -> { return "image/webp"; }
                    case "heic" -> { return "image/heic"; }
                    case "tif", "tiff" -> { return "image/tiff"; }
                    case "svg" -> { return "image/svg+xml"; }
                    case "pdf" -> { return "application/pdf"; }
                    case "txt" -> { return "text/plain"; }
                    case "csv" -> { return "text/csv"; }
                    case "md", "markdown" -> { return "text/markdown"; }
                    case "json" -> { return "application/json"; }
                    default -> {
                        String mapped = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                        if (mapped != null && isSupportedMimeType(mapped)) {
                            return mapped.toLowerCase(Locale.ROOT);
                        }
                    }
                }
            }
        }
        return "";
    }

    static String sanitizeName(String rawName, String fallback, boolean forceJpegExtension) {
        String clean = rawName == null ? "" : rawName.trim().replaceAll("[\\r\\n\\t/\\\\]+", "_");
        if (clean.isEmpty()) clean = fallback;
        if (forceJpegExtension) {
            int dot = clean.lastIndexOf('.');
            String base = dot > 0 ? clean.substring(0, dot) : clean;
            if (base.length() > MAX_NAME_CHARS - 4) {
                base = base.substring(0, MAX_NAME_CHARS - 4);
            }
            return base + ".jpg";
        }
        if (clean.length() > MAX_NAME_CHARS) {
            clean = clean.substring(0, MAX_NAME_CHARS);
        }
        return clean;
    }

    static List<AttachmentItem> readMultipleUris(Context context, List<Uri> uris, int maxItems, String fallbackPrefix) {
        List<AttachmentItem> out = new ArrayList<>();
        if (context == null || uris == null || uris.isEmpty() || maxItems <= 0) return out;
        int limit = Math.min(MAX_ATTACHMENTS, maxItems);
        int index = 1;
        for (Uri uri : uris) {
            if (out.size() >= limit) break;
            if (uri == null) continue;
            AttachmentItem item = fromUri(context, uri, fallbackPrefix + "_" + index);
            index++;
            if (item != null && canAddToBatch(out, item)) {
                out.add(item);
            }
        }
        return out;
    }
}
