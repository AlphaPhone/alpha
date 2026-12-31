package ai.alphacompute.alphaphone;

import ai.eliza.os.agent.AgentService;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.util.Base64;
import com.getcapacitor.JSObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** In-memory inbox for screenshots awaiting confirmation from the focused Ask Alpha draft. */
public final class PendingScreenshotHandoff {
    public static final String ACTION_ADD_SCREENSHOT_TO_CHAT =
        "ai.alphacompute.action.ADD_SCREENSHOT_TO_CHAT";
    public static final String EXTRA_SOURCE_PACKAGE =
        "ai.alphacompute.extra.SCREENSHOT_SOURCE_PACKAGE";
    static final String ACTION_INTERNAL_INTAKE =
        "ai.alphacompute.alphaphone.SCREENSHOT_INTAKE";
    static final String EXTRA_INTERNAL_NONCE =
        "alpha.screenshotIntakeNonce";

    static final int MAX_IMAGES = 4;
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

    /** Validated image attachment matching Ask Alpha's Photos -> Chat payload shape. */
    public record StagedScreenshot(
        String id,
        String name,
        String mimeType,
        byte[] bytes,
        String sourcePackage
    ) {
        JSObject toJson() {
            JSObject out = new JSObject();
            out.put("id", id);
            out.put("name", name);
            out.put("mimeType", mimeType);
            out.put("data", Base64.encodeToString(bytes, Base64.NO_WRAP));
            if (sourcePackage != null && !sourcePackage.isEmpty()) {
                out.put("sourcePackage", sourcePackage);
            }
            return out;
        }
    }

    record Visit(String scope, int generation, long epoch) {
        static Visit current(Context app) {
            long epoch = AgentService.channel().policy().servingEpoch();
            var owner = AlphaAgentCredentials.preferenceVisit(app);
            if (owner == null || epoch != AgentService.channel().policy().servingEpoch()) return null;
            return new Visit(owner.scope(), owner.generation(), epoch);
        }

        boolean accepts(Visit next) {
            return next != null && scope.equals(next.scope) && generation == next.generation
                && (epoch == 0 || epoch == next.epoch);
        }
    }

    record Window(Object host, long visit) {}

    static final class Ticket {
        final Uri source;
        private final long receivedAt = SystemClock.elapsedRealtime();
        private final String nonce = UUID.randomUUID().toString();
        private Visit visit;
        private StagedScreenshot screenshot;
        private Object verifiedHost;
        private Window reader;
        private String draft;

        private Ticket(Uri source, Visit visit) {
            this.source = source;
            this.visit = visit;
        }
    }

    private record Receipt(Uri source, long receivedAt) {}

    private static final LinkedHashMap<Uri, Ticket> pending = new LinkedHashMap<>();
    private static final ArrayDeque<Receipt> receipts = new ArrayDeque<>();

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
        if (candidate == null || !"content".equals(candidate.getScheme()) || candidate.getAuthority() == null
            || candidate.getAuthority().isBlank() || candidate.toString().length() > 4096) return null;
        return candidate.getAuthority().contains("@") ? null : candidate;
    }

    static Uri sharedUri(Intent intent) {
        if (!isSupportedAction(intent) || (intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) return null;
        Uri uri = extractContentUri(intent);
        if (uri == null || intent.getData() != null && !uri.equals(intent.getData())) return null;
        ClipData clip = intent.getClipData();
        if (clip == null) return intent.getData();
        return clip.getItemCount() == 1 && uri.equals(clip.getItemAt(0).getUri()) ? uri : null;
    }

    public static Uri savedUri(Intent intent) {
        try {
            Uri source = sharedUri(intent);
            if (source == null || !isSavedScreenshot(intent, source) || Build.VERSION.SDK_INT < 33
                || !source.equals(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class))) return null;
            String origin = intent.getStringExtra(EXTRA_SOURCE_PACKAGE);
            return origin != null && !origin.isBlank() && origin.length() <= 255 && !isBlockedSourcePackage(origin) ? source : null;
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    static boolean isSavedScreenshot(Intent intent, Uri source) {
        return ACTION_ADD_SCREENSHOT_TO_CHAT.equals(intent.getAction()) && "image/png".equals(intent.getType())
            && "media".equals(source.getAuthority()) && source.equals(intent.getData()) && intent.getClipData() != null
            && intent.hasExtra(Intent.EXTRA_STREAM)
            && (intent.getFlags() & (Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)) == 0;
    }

    static String resolveAllowedMimeType(String resolvedType, String intentType) {
        String primary = normalizeMime(resolvedType);
        if (primary != null && !"image/*".equals(primary) && !"application/octet-stream".equals(primary)) {
            return ALLOWED_IMAGE_TYPES.contains(primary) ? primary : null;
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
        }
        return chosen;
    }

    private static String cleanFileName(String raw) {
        if (raw == null) return null;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length() && out.length() < MAX_NAME_LENGTH; i++) {
            char ch = raw.charAt(i);
            if (ch < 32 || ch == 127) continue;
            if (ch == '/' || ch == '\\' || ch == ':') {
                out.append('-');
            } else {
                out.append(ch);
            }
        }
        int start = 0;
        while (start < out.length() && (out.charAt(start) == '.' || out.charAt(start) == '-' || out.charAt(start) <= ' ')) start++;
        String cleaned = out.substring(start).trim();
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
            if (Thread.currentThread().isInterrupted()) return null;
            total += read;
            if (total > maxBytes) {
                return null;
            }
            out.write(buffer, 0, read);
        }
        return total == 0 ? null : out.toByteArray();
    }

    private static synchronized void expire() {
        long cutoff = SystemClock.elapsedRealtime() - TTL_MS;
        pending.values().removeIf(ticket -> ticket.receivedAt <= cutoff);
        receipts.removeIf(receipt -> receipt.receivedAt() <= cutoff);
    }

    static synchronized Ticket reserve(Uri source, Visit visit) {
        expire();
        if (visit == null) return null;
        pending.values().removeIf(ticket -> !ticket.visit.accepts(visit));
        if (pending.size() >= MAX_IMAGES || pending.containsKey(source) || availableBytes() == 0) return null;
        for (Receipt receipt : receipts) if (receipt.source().equals(source)) return null;
        Ticket ticket = new Ticket(source, visit);
        pending.put(source, ticket);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(PendingScreenshotHandoff::expire, TTL_MS);
        return ticket;
    }

    private static int availableBytes() {
        int remaining = MAX_IMAGE_BYTES;
        for (Ticket ticket : pending.values()) {
            if (ticket.screenshot != null) remaining -= ticket.screenshot.bytes().length;
        }
        return remaining;
    }

    static synchronized int readLimit(Ticket ticket) {
        expire();
        return pending.get(ticket.source) == ticket && ticket.screenshot == null ? availableBytes() : 0;
    }

    static synchronized String offer(Ticket ticket, StagedScreenshot screenshot) {
        if (screenshot.bytes().length == 0 || screenshot.bytes().length > readLimit(ticket)) return null;
        ticket.screenshot = screenshot;
        return ticket.nonce;
    }

    static synchronized void abandon(Ticket ticket) {
        if (ticket.verifiedHost == null) pending.remove(ticket.source, ticket);
    }

    static synchronized boolean verifyNonce(String nonce, Object host) {
        expire();
        for (Ticket ticket : pending.values()) {
            if (ticket.nonce.equals(nonce) && ticket.screenshot != null && ticket.verifiedHost == null) {
                ticket.verifiedHost = host;
                pending.remove(ticket.source);
                pending.put(ticket.source, ticket);
                return true;
            }
        }
        return false;
    }

    static synchronized boolean clearIfNonce(String nonce) {
        return pending.values().removeIf(ticket -> ticket.verifiedHost == null && ticket.nonce.equals(nonce));
    }

    static synchronized boolean hasPending() {
        expire();
        for (Ticket ticket : pending.values()) if (ticket.verifiedHost != null) return true;
        return false;
    }

    private static Ticket head(Visit visit, Window window) {
        expire();
        if (visit == null || visit.epoch() <= 0) return null;
        pending.values().removeIf(ticket -> !ticket.visit.accepts(visit));
        for (Ticket ticket : pending.values()) {
            if (ticket.verifiedHost == window.host()) return ticket;
        }
        return null;
    }

    static synchronized StagedScreenshot peek(Visit visit, Window window, String draft) {
        if (visit == null || visit.epoch() <= 0 || draft == null || draft.isBlank() || draft.length() > 4096) return null;
        pending.values().removeIf(ticket -> ticket.verifiedHost == window.host()
            && ticket.draft != null && !ticket.draft.equals(draft));
        Ticket first = head(visit, window);
        if (first == null) return null;
        for (Ticket ticket : pending.values()) {
            if (ticket.verifiedHost == window.host()) {
                ticket.draft = draft;
                ticket.visit = visit;
            }
        }
        return first.screenshot;
    }

    static synchronized boolean claim(StagedScreenshot screenshot, Visit visit, Window window) {
        Ticket ticket = head(visit, window);
        if (ticket == null || ticket.screenshot != screenshot) return false;
        ticket.reader = window;
        return true;
    }

    static synchronized boolean acknowledge(String id, Visit visit, Window window, boolean staged) {
        Ticket ticket = head(visit, window);
        if (ticket == null || !window.equals(ticket.reader) || !ticket.screenshot.id().equals(id)) return false;
        pending.remove(ticket.source);
        if (staged) {
            if (receipts.size() == MAX_IMAGES) receipts.removeFirst();
            receipts.addLast(new Receipt(ticket.source, ticket.receivedAt));
        }
        return true;
    }

    static synchronized void release(Object host) {
        pending.values().removeIf(ticket -> ticket.verifiedHost == host);
    }

    static synchronized void clear() {
        pending.clear();
        receipts.clear();
    }
}
