package ai.alphacompute.ipc;

import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.IAlphaBrowserPageReply;

oneway interface IAlphaBrowserPageSource {
    void readPage(String ownerScope, long epoch, String tabId, String revision, String url, IAlphaBrowserPageReply reply);
    void bindTabs(String ownerScope, long epoch, long deadlineMs, String ticket, String tab, String revision, IAlphaActionCallback reply);
    void changeTab(long deadlineMs, String ticket, String operation, String target, boolean privateTab, boolean commit, IAlphaActionCallback reply);
    void controlPage(String ownerScope, long epoch, long deadlineMs, String ticket, String tabId, String revision, String commandJson, IAlphaActionCallback reply);
}
