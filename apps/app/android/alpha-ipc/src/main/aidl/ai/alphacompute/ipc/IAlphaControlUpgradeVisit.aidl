package ai.alphacompute.ipc;

interface IAlphaControlUpgradeVisit {
    boolean current(long servingEpoch);
    boolean claim(boolean notes, boolean systemControls);
}
