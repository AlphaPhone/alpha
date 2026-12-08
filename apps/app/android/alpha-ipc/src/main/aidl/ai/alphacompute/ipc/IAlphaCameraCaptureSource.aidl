package ai.alphacompute.ipc;

import ai.alphacompute.ipc.IAlphaActionCallback;
import android.os.ParcelFileDescriptor;

interface IAlphaCameraCaptureSource {
    ParcelFileDescriptor take(String claim);
    boolean armReturn(String claim, String nonce, IAlphaActionCallback callback);
}
