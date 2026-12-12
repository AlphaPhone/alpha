package ai.alphacompute.ipc;

import ai.alphacompute.ipc.IAlphaActionCallback;

/** One-shot action on a signed, currently displayed Files listing. The receipt never includes a path. */
oneway interface IAlphaFilesActionSource {
    void prepare(String ownerScope, long epoch, long deadlineMs, String ticket, String parent, String name, int shown, IAlphaActionCallback reply);
    void verify(String ownerScope, long epoch, long deadlineMs, String ticket, IAlphaActionCallback reply);
    void commit(String ownerScope, long epoch, long deadlineMs, String ticket, IAlphaActionCallback reply);
    void bindFrame(String ownerScope, long epoch, long deadlineMs, String visit, IAlphaActionCallback reply);
    void prepareBound(String ownerScope, long epoch, long deadlineMs, String ticket, String visit, String path, int shown, String filterUri, IAlphaActionCallback reply);
}
