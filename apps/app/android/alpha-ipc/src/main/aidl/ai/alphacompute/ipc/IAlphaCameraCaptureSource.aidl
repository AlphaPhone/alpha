package ai.alphacompute.ipc;

import android.os.ParcelFileDescriptor;

interface IAlphaCameraCaptureSource {
    ParcelFileDescriptor take(String claim);
}
