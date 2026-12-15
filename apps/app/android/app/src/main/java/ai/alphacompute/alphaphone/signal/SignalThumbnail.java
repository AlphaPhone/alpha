package ai.alphacompute.alphaphone.signal;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.ByteArrayOutputStream;
import java.util.Base64;

/** A small re-encoded JPEG. Raw contact data, EXIF and file references never leave the parser. */
final class SignalThumbnail {
    static final int MAX_SOURCE_BYTES = 256 * 1024;
    static final int MAX_ENCODED = 4096;
    private static final int EDGE = 64;
    final String encoded;

    private SignalThumbnail(String encoded) {
        this.encoded = encoded;
    }

    static SignalThumbnail stored(String value) {
        return value != null && value.startsWith("/9j/") && value.length() <= MAX_ENCODED
            ? new SignalThumbnail(value) : null;
    }

    static SignalThumbnail decode(byte[] data) {
        return decode(data, MAX_SOURCE_BYTES);
    }

    static SignalThumbnail decode(byte[] data, int maxSourceBytes) {
        if (data == null || maxSourceBytes <= 0 || data.length < 8 || data.length > maxSourceBytes) return null;
        boolean jpeg = data[0] == (byte) 0xff && data[1] == (byte) 0xd8
            && data[data.length - 2] == (byte) 0xff && data[data.length - 1] == (byte) 0xd9;
        boolean png = data[0] == (byte) 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G';
        if (!jpeg && !png) return null;
        Bitmap decoded = null;
        Bitmap square = null;
        Bitmap small = null;
        try {
            var opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (opts.outWidth < 1 || opts.outHeight < 1 || opts.outWidth > 2048 || opts.outHeight > 2048 ||
                !(jpeg ? "image/jpeg" : "image/png").equals(opts.outMimeType)) return null;
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = 1;
            while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > EDGE * 2) opts.inSampleSize *= 2;
            decoded = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (decoded == null) return null;
            int side = Math.min(decoded.getWidth(), decoded.getHeight());
            square = Bitmap.createBitmap(decoded, (decoded.getWidth() - side) / 2, (decoded.getHeight() - side) / 2, side, side);
            small = Bitmap.createScaledBitmap(square, EDGE, EDGE, true);
            var bytes = new ByteArrayOutputStream();
            if (!small.compress(Bitmap.CompressFormat.JPEG, 72, bytes) || bytes.size() > MAX_ENCODED * 3 / 4) return null;
            return stored(Base64.getEncoder().encodeToString(bytes.toByteArray()));
        } catch (RuntimeException invalid) {
            return null;
        } finally {
            if (small != null && small != square) small.recycle();
            if (square != null && square != decoded) square.recycle();
            if (decoded != null) decoded.recycle();
        }
    }
}
