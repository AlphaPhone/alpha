package ai.alphacompute.ipc;

/** One synchronous Settings callback, restricted to this reviewed appearance and current Core session. */
interface IAlphaAppearanceClaim {
    boolean claim(String theme);
}
