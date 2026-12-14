package ai.alphacompute.ipc;

import java.util.regex.Pattern;

/** Shared allowlist for native snapshots and Ask Alpha. Other apps have no selection on this channel. */
public final class NativeSelection {
    private NativeSelection() {}

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:@=+-]{0,511}");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:@=+-]{0,255}");
    private static final Pattern ETAG = Pattern.compile("(?:W/)?\"[!#-~]+\"");
    private static final Pattern MAP_HANDLE = Pattern.compile("maps_[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}");
    private static final Pattern MAP_REVISION = Pattern.compile("0|[1-9][0-9]{0,15}");

    public static boolean accepts(
        String view, String screen, String kind, String id, String revision,
        String accountId, String sourceRevision, String occurrenceId
    ) {
        if (id == null || !ID.matcher(id).matches()) return false;
        if ("calendar".equals(view)) {
            return "event_detail".equals(screen) && ("calendar-event".equals(kind) || "canonical-calendar-event".equals(kind))
                && (revision == null || TOKEN.matcher(revision).matches() || revision.length() <= 256 && ETAG.matcher(revision).matches())
                && (accountId == null || TOKEN.matcher(accountId).matches())
                && (sourceRevision == null || TOKEN.matcher(sourceRevision).matches())
                && (occurrenceId == null || TOKEN.matcher(occurrenceId).matches());
        }
        if (accountId != null || sourceRevision != null || occurrenceId != null) return false;
        if ("notes".equals(view)) {
            return "editor".equals(screen) && "canonical-note".equals(kind) && (revision == null || TOKEN.matcher(revision).matches());
        }
        if (!"maps".equals(view) || !MAP_HANDLE.matcher(id).matches() || revision == null
            || !MAP_REVISION.matcher(revision).matches() || Long.parseLong(revision) > 9_007_199_254_740_991L) return false;
        if ("place-detail".equals(screen)) return "map-place".equals(kind);
        return ("directions".equals(screen) || "navigation".equals(screen)) && ("map-place".equals(kind) || "map-route".equals(kind));
    }
}
