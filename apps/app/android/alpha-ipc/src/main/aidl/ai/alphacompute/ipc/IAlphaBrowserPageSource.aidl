package ai.alphacompute.ipc;

import ai.alphacompute.ipc.IAlphaBrowserPageReply;

oneway interface IAlphaBrowserPageSource {
    void readPage(String ownerScope, long epoch, String tabId, String revision, String url, IAlphaBrowserPageReply reply);
}
