package ai.alphacompute.runtime;

import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.IAlphaCameraCaptureSource;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import com.getcapacitor.JSObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

final class BorrowedCameraCapture implements AutoCloseable {
    static final String PATH = "/_alpha_camera_capture_/";
    private static final Pattern RANGE = Pattern.compile("bytes=([0-9]{0,12})-([0-9]{0,12})");
    private final ParcelFileDescriptor file;
    private final IAlphaCameraCaptureSource sourceBinder;
    private final String claim;
    private final String kind;
    private final String mime;
    private final String source;
    private final long bytes;
    private final Dimensions dimensions;
    private boolean closed;
    private boolean returnStarted;

    private record Dimensions(int width, int height, double duration) {}
    private record Span(long start, long end) {}

    private BorrowedCameraCapture(ParcelFileDescriptor file, IAlphaCameraCaptureSource sourceBinder, String claim, String kind,
        long bytes, Dimensions dimensions) {
        this.file = file;
        this.sourceBinder = sourceBinder;
        this.claim = claim;
        this.kind = kind;
        this.bytes = bytes;
        this.dimensions = dimensions;
        boolean photo = AlphaCameraCaptureHandoff.PHOTO.equals(kind);
        mime = photo ? "image/jpeg" : "video/mp4";
        source = "https://" + AlphaCameraCaptureHandoff.PHOTOS_CAPTURE_HOST + PATH + UUID.randomUUID() + (photo ? ".jpg" : ".mp4");
    }

    static BorrowedCameraCapture inspect(ParcelFileDescriptor file, IAlphaCameraCaptureSource sourceBinder, String claim, String kind) {
        if (file == null || sourceBinder == null) return null;
        try {
            boolean photo = AlphaCameraCaptureHandoff.PHOTO.equals(kind);
            var descriptor = file.getFileDescriptor();
            var stat = Os.fstat(descriptor);
            long bytes = stat.st_size;
            if (!OsConstants.S_ISREG(stat.st_mode) || bytes <= 12 || bytes > (photo ? 32L : 100L) * 1024 * 1024
                || (Os.fcntlInt(descriptor, OsConstants.F_GETFL, 0) & OsConstants.O_ACCMODE) != OsConstants.O_RDONLY) {
                return null;
            }
            Dimensions size = photo ? photoSize(file) : videoSize(file);
            if (size.width() <= 0 || size.height() <= 0 || size.width() > 16_384 || size.height() > 16_384) return null;
            return new BorrowedCameraCapture(file, sourceBinder, claim, kind, bytes, size);
        } catch (ErrnoException | IOException | RuntimeException unavailable) {
            return null;
        }
    }

    private static Dimensions photoSize(ParcelFileDescriptor file) throws IOException {
        try (var input = new ParcelFileDescriptor.AutoCloseInputStream(file.dup())) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(input, null, options);
            if (!"image/jpeg".equals(options.outMimeType)) throw new IOException();
            return new Dimensions(options.outWidth, options.outHeight, 0);
        }
    }

    private static Dimensions videoSize(ParcelFileDescriptor file) throws IOException {
        byte[] head = new byte[12];
        try {
            if (Os.pread(file.getFileDescriptor(), head, 0, head.length, 0) != head.length
                || head[4] != 'f' || head[5] != 't' || head[6] != 'y' || head[7] != 'p') throw new IOException();
        } catch (ErrnoException failure) {
            throw new IOException(failure);
        }
        try (var metadata = new MediaMetadataRetriever()) {
            metadata.setDataSource(file.getFileDescriptor());
            int width = Integer.parseInt(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int height = Integer.parseInt(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            long durationMs = Long.parseLong(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            if (durationMs <= 0) throw new IOException();
            String rotation = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            return "90".equals(rotation) || "270".equals(rotation)
                ? new Dimensions(height, width, durationMs / 1000.0)
                : new Dimensions(width, height, durationMs / 1000.0);
        }
    }

    boolean matches(String claim) {
        return this.claim.equals(claim);
    }

    boolean armReturn(String nonce, IAlphaActionCallback callback) {
        synchronized (this) {
            if (closed || returnStarted || callback == null || !AlphaCameraCaptureHandoff.validClaim(nonce) || claim.equals(nonce)) {
                return false;
            }
            returnStarted = true;
        }
        try {
            return sourceBinder.armReturn(claim, nonce, callback);
        } catch (RemoteException | RuntimeException unavailable) {
            return false;
        }
    }

    String screenLayer() {
        return AlphaCameraCaptureHandoff.VIDEO.equals(kind) ? AlphaCameraCaptureHandoff.VIDEO_LAYER : AlphaCameraCaptureHandoff.PHOTO_LAYER;
    }

    JSObject read() {
        return new JSObject().put("kind", kind).put("source", source)
            .put("width", dimensions.width()).put("height", dimensions.height()).put("duration", dimensions.duration());
    }

    WebResourceResponse serve(WebResourceRequest request) {
        if (request.isForMainFrame() || !source.equals(request.getUrl().toString())) return missing();
        boolean head = "HEAD".equals(request.getMethod());
        if (!head && !"GET".equals(request.getMethod())) return missing();
        String range = null;
        for (var header : request.getRequestHeaders().entrySet()) {
            if ("Range".equalsIgnoreCase(header.getKey())) range = header.getValue();
        }
        Span span = range == null ? new Span(0, bytes - 1) : span(range);
        if (span == null) return new WebResourceResponse(mime, null, 416, "Range Not Satisfiable",
            Map.of("Content-Range", "bytes */" + bytes, "Cache-Control", "no-store"), empty());
        var headers = new LinkedHashMap<String, String>();
        headers.put("Cache-Control", "no-store");
        headers.put("Cross-Origin-Resource-Policy", "same-origin");
        headers.put("X-Content-Type-Options", "nosniff");
        headers.put("Accept-Ranges", "bytes");
        if (range != null) headers.put("Content-Range", "bytes " + span.start() + "-" + span.end() + "/" + bytes);
        return new WebResourceResponse(mime, null, range == null ? 200 : 206,
            range == null ? "OK" : "Partial Content", headers, stream(span, head));
    }

    private Span span(String header) {
        var match = RANGE.matcher(header);
        if (!match.matches()) return null;
        String from = match.group(1);
        String to = match.group(2);
        if (from.isEmpty()) {
            if (to.isEmpty()) return null;
            long suffix = Long.parseLong(to);
            return suffix > 0 ? new Span(Math.max(0, bytes - suffix), bytes - 1) : null;
        }
        long start = Long.parseLong(from);
        long end = to.isEmpty() ? bytes - 1 : Math.min(bytes - 1, Long.parseLong(to));
        return start <= end ? new Span(start, end) : null;
    }

    /** WebView seeks from zero and derives its Content-Length before consuming the bounded response body. */
    private InputStream stream(Span span, boolean head) {
        long limit = span.end() + 1;
        return new InputStream() {
            private long at;
            private final byte[] one = new byte[1];

            @Override public int available() throws IOException {
                requireOpen();
                return Math.toIntExact(limit - at);
            }

            @Override public long skip(long count) throws IOException {
                requireOpen();
                long skipped = Math.min(Math.max(count, 0), limit - at);
                at += skipped;
                return skipped;
            }

            @Override public int read() throws IOException {
                return read(one, 0, 1) == -1 ? -1 : Byte.toUnsignedInt(one[0]);
            }

            @Override public int read(byte[] target, int offset, int count) throws IOException {
                if (count == 0) return 0;
                if (head || at >= limit) return -1;
                if (at < span.start()) throw new IOException();
                int read = readAt(target, offset, (int) Math.min(count, limit - at), at);
                at += read;
                return read == 0 ? -1 : read;
            }
        };
    }

    private synchronized void requireOpen() throws IOException {
        if (closed) throw new IOException();
    }

    private synchronized int readAt(byte[] target, int offset, int count, long at) throws IOException {
        requireOpen();
        try {
            return Os.pread(file.getFileDescriptor(), target, offset, count, at);
        } catch (ErrnoException failure) {
            throw new IOException(failure);
        }
    }

    static WebResourceResponse missing() {
        return new WebResourceResponse("text/plain", null, 404, "Not Found", Map.of("Cache-Control", "no-store"), empty());
    }

    private static InputStream empty() {
        return new ByteArrayInputStream(new byte[0]);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        closeFile(file);
    }

    static void closeFile(ParcelFileDescriptor file) {
        if (file == null) return;
        try {
            file.close();
        } catch (IOException ignored) {
        }
    }
}
