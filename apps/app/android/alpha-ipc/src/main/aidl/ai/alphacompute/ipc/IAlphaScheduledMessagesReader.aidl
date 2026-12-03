package ai.alphacompute.ipc;

import ai.alphacompute.ipc.IAlphaScheduledMessagesScope;

interface IAlphaScheduledMessagesReader {
    oneway void read(long startAt, long endAt, long deadline, IAlphaScheduledMessagesScope scope);
    oneway void cancel(IAlphaScheduledMessagesScope scope);
}
