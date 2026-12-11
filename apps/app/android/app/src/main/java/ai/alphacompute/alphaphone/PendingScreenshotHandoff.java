package ai.alphacompute.alphaphone;

import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import com.getcapacitor.JSObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded, single-consume handoff for incoming screenshots staged into the Ask Alpha composer. */
public final class PendingScreenshotHandoff {
    public static final String ACTION_ADD_SCREENSHOT_TO_CHAT =
        "ai.alphacompute.action.ADD_SCREENSHOT_TO_CHAT";
    public static final String EXTRA_SOURCE_PACKAGE =
        "ai.alphacompute.extra.SCREENSHOT_SOURCE_PACKAGE";
    static final String ACTION_INTERNAL_INTAKE =
        "ai.alphacompute.alphaphone.SCREENSHOT_INTAKE";
    static final String EXTRA_INTERNAL_NONCE =
        "alpha.screenshotIntakeNonce";

    static final int MAX_IMAGE_BYTES = 20 * 1024 * 1024;
    static final int MAX_NAME_LENGTH = 255;
    static final long TTL_MS = 60_000L;

    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of(
        "image/png",
        "image/jpeg",
        "image/webp",
        "image/gif",
        "image/heic",
        "image/tiff"
    );

    private static final Set<String> BLOCKED_SOURCE_PACKAGES = Set.of(
        "ai.alphacompute.os.overlay",
        "ai.alphacompute.native.assistant"
    );

    /** Validated image attachment matching Ask Alpha's unified Photos -> Chat payload shape. */
    public record StagedScreenshot(
        String id,
        String name,
        String mimeType,
        String data,
        String sourcePackage,
        long stagedAt
    ) {
        JSObject toJson() {
            JSObject out = new JSObject();
            out.put("id", id);
            out.put("name", name);
            out.put("mimeType", mimeType);
            out.put("data", data);
            if (sourcePackage != null && !sourcePackage.isEmpty()) {
                out.put("sourcePackage", sourcePackage);
            }
            return out;
        }
    }

    private record PendingEntry(String nonce, StagedScreenshot screenshot, boolean nonceVerified) {}

    private static final AtomicReference<PendingEntry> pending = new AtomicReference<>();

    private PendingScreenshotHandoff() {}

    static boolean isSupportedAction(Intent intent) {
        if (intent == null) return false;
        if ((intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return false;
        String action = intent.getAction();
        return ACTION_ADD_SCREENSHOT_TO_CHAT.equals(action) || Intent.ACTION_SEND.equals(action);
    }

    static boolean isBlockedSourcePackage(String sourcePackage) {
        return sourcePackage != null && BLOCKED_SOURCE_PACKAGES.contains(sourcePackage.trim());
    }

    @SuppressWarnings("deprecation")
    static Uri extractContentUri(Intent intent) {
        if (intent == null) return null;
        Uri candidate = null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                candidate = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            } else {
                Object raw = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (raw instanceof Uri parsed) {
                    candidate = parsed;
                }
            }
        } catch (RuntimeException ignored) {
            candidate = null;
        }
        if (candidate == null) {
            ClipData clip = intent.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                ClipData.Item first = clip.getItemAt(0);
                if (first != null) {
                    candidate = first.getUri();
                }
            }
        }
        if (candidate == null) {
            candidate = intent.getData();
        }
        return candidate != null && "content".equals(candidate.getScheme()) ? candidate : null;
    }

    static String resolveAllowedMimeType(String resolvedType, String intentType) {
        String primary = normalizeMime(resolvedType);
        if (primary != null && ALLOWED_IMAGE_TYPES.contains(primary)) {
            return primary;
        }
        String secondary = normalizeMime(intentType);
        if (secondary != null && ALLOWED_IMAGE_TYPES.contains(secondary)) {
            return secondary;
        }
        return null;
    }

    private static String normalizeMime(String raw) {
        if (raw == null) return null;
        int semi = raw.indexOf(';');
        String cleaned = (semi >= 0 ? raw.substring(0, semi) : raw).trim().toLowerCase(Locale.ROOT);
        if ("image/jpg".equals(cleaned)) {
            return "image/jpeg";
        }
        return cleaned.isEmpty() ? null : cleaned;
    }

    static String sanitizeDisplayName(String queriedName, String subjectFallback, String mimeType) {
        String ext = extensionForMime(mimeType);
        String chosen = cleanFileName(queriedName);
        if (chosen == null) {
            chosen = cleanFileName(subjectFallback);
        }
        if (chosen == null) {
            return "Screenshot" + ext;
        }
        if (!hasImageExtension(chosen)) {
            int maxBase = MAX_NAME_LENGTH - ext.length();
            String base = chosen.length() > maxBase ? chosen.substring(0, maxBase).trim() : chosen;
            chosen = (base.isEmpty() ? "Screenshot" : base) + ext;
        } else if (chosen.length() > MAX_NAME_LENGTH) {
            int dot = chosen.lastIndexOf('.');
            String existingExt = dot > 0 && dot < chosen.length() - 1 ? chosen.substring(dot) : ext;
            int maxBase = Math.max(1, MAX_NAME_LENGTH - existingExt.length());
            chosen = chosen.substring(0, Math.min(dot > 0 ? dot : chosen.length(), maxBase)) + existingExt;
        }
        return chosen;
    }

    private static String cleanFileName(String raw) {
        if (raw == null) return null;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch < 32 || ch == 127) continue;
            if (ch == '/' || ch == '\\' || ch == ':') {
                out.append('-');
            } else {
                out.append(ch);
            }
        }
        String cleaned = out.toString().trim();
        while (cleaned.startsWith(".") || cleaned.startsWith("-")) {
            cleaned = cleaned.substring(1).trim();
        }
        return cleaned.isEmpty() ? null : cleaned;
    }

    private static boolean hasImageExtension(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png")
            || lower.endsWith(".jpg")
            || lower.endsWith(".jpeg")
            || lower.endsWith(".webp")
            || lower.endsWith(".gif")
            || lower.endsWith(".heic")
            || lower.endsWith(".tif")
            || lower.endsWith(".tiff");
    }

    private static String extensionForMime(String mimeType) {
        if ("image/jpeg".equals(mimeType)) return ".jpg";
        if ("image/webp".equals(mimeType)) return ".webp";
        if ("image/gif".equals(mimeType)) return ".gif";
        if ("image/heic".equals(mimeType)) return ".heic";
        if ("image/tiff".equals(mimeType)) return ".tiff";
        return ".png";
    }

    static byte[] readBoundedBytes(InputStream input, int maxBytes) throws IOException {
        if (input == null || maxBytes <= 0) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                return null;
            }
            out.write(buffer, 0, read);
        }
        return total == 0 ? null : out.toByteArray();
    }

    static String offer(StagedScreenshot screenshot) {
        if (screenshot == null) return null;
        String nonce = UUID.randomUUID().toString();
        pending.set(new PendingEntry(nonce, screenshot, false));
        return nonce;
    }

    static boolean verifyNonce(String nonce) {
        if (nonce == null || nonce.isEmpty()) return false;
        while (true) {
            PendingEntry current = pending.get();
            if (current == null || current.nonceVerified() || !current.nonce().equals(nonce)) {
                return false;
            }
            PendingEntry verified = new PendingEntry(current.nonce(), current.screenshot(), true);
            if (pending.compareAndSet(current, verified)) {
                return true;
            }
        }
    }

    static boolean clearIfNonce(String nonce) {
        if (nonce == null || nonce.isEmpty()) return false;
        while (true) {
            PendingEntry current = pending.get();
            if (current == null || !current.nonce().equals(nonce)) {
                return false;
            }
            if (pending.compareAndSet(current, null)) {
                return true;
            }
        }
    }

    static boolean hasPending() {
        return hasPending(System.currentTimeMillis());
    }

    static boolean hasPending(long nowMs) {
        PendingEntry current = pending.get();
        if (current == null) return false;
        StagedScreenshot screenshot = current.screenshot();
        if (nowMs - screenshot.stagedAt() > TTL_MS || nowMs < screenshot.stagedAt() - TTL_MS) {
            pending.compareAndSet(current, null);
            return false;
        }
        return true;
    }

    static StagedScreenshot take() {
        return take(System.currentTimeMillis());
    }

    static StagedScreenshot take(long nowMs) {
        PendingEntry current = pending.getAndSet(null);
        if (current == null) return null;
        StagedScreenshot screenshot = current.screenshot();
        if (nowMs - screenshot.stagedAt() > TTL_MS || nowMs < screenshot.stagedAt() - TTL_MS) {
            return null;
        }
        return screenshot;
    }

    static void clearForTest() {
        pending.set(null);
    }
}
