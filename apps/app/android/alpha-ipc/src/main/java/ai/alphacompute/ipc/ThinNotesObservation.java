package ai.alphacompute.ipc;

import android.content.ComponentName;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;

/** The two fixed public list labels a packaged Notes Activity may report to the elected Assistant. */
public final class ThinNotesObservation {
    public static final String PACKAGE = "ai.alphacompute.notes";
    public static final ComponentName COMPONENT = new ComponentName(PACKAGE, "ai.alphacompute.thinapp.ThinAppActivity");
    public static final String ACTION = "ai.alphacompute.thin-notes.observe.v1";
    public static final String LABELS = "labels";

    private ThinNotesObservation() {}

    public static List<String> labels(String value) {
        if (value == null || value.length() > 64) return null;
        try {
            JSONArray json = new JSONArray(value);
            if (json.length() < 1 || json.length() > 3 || !"Notes".equals(json.opt(0))) return null;
            List<String> labels = new ArrayList<>();
            labels.add("Notes");
            for (int index = 1; index < json.length(); index++) {
                if (!(json.opt(index) instanceof String label) || !("New note".equals(label) || "Notes options".equals(label))
                    || labels.contains(label)) return null;
                labels.add(label);
            }
            return List.copyOf(labels);
        } catch (JSONException invalid) {
            return null;
        }
    }
}
