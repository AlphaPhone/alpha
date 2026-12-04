package ai.alphacompute.ipc;

interface IAlphaScheduledMessagesScope {
    boolean current();
    oneway void answered(String result);
}
