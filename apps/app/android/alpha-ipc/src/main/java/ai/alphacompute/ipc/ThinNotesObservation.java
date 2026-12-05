package ai.alphacompute.ipc;

import android.content.ComponentName;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The public Notes labels and transient screen actions shared by the packaged Activity and the elected Assistant. */
public final class ThinNotesObservation {
    private static final String THIN_ACTIVITY = "ai.alphacompute.thinapp.ThinAppActivity";
    public static final String PACKAGE = "ai.alphacompute.notes";
    public static final ComponentName COMPONENT = new ComponentName(PACKAGE, THIN_ACTIVITY);
    public static final String ACTION = "ai.alphacompute.thin-notes.observe.v1";
    public static final String APP_ACTION = "ai.alphacompute.thin-web.screen.v1";
    public static final String LABELS = "labels";
    public static final String OFFER = "offer";
    public static final String ID = "id";
    public static final String VALUE = "value";
    public static final String STATUS = "status";
    public static final String VIEW = "notes";
    public static final String PROTOCOL = "ai.alphacompute.screen.v1";

    public record Control(String id, String role, String label) {}
    public record Offer(long revision, String layer, List<Control> controls) {}
    public record Profile(AlphaSuitePolicy.AppRule app, String carrier) {}

    private ThinNotesObservation() {}

    public static Profile profileFor(ComponentName component) {
        if (component == null || !THIN_ACTIVITY.equals(component.getClassName())) return null;
        var app = AlphaSuitePolicy.defaults().ruleForPackage(component.getPackageName());
        if (app == null || !"app".equals(app.surface())) return null;
        return switch (app.id()) {
            case "notes" -> new Profile(app, ACTION);
            case "clock" -> new Profile(app, APP_ACTION);
            default -> null;
        };
    }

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

    public static Offer offer(String encoded) {
        return offer(profileFor(COMPONENT), encoded);
    }

    public static Offer offer(Profile profile, String encoded) {
        if (profile == null || encoded == null || encoded.length() > 1_024) return null;
        try {
            JSONObject json = new JSONObject(encoded);
            if (json.length() != 5 || !PROTOCOL.equals(json.opt("protocol")) || !profile.app().id().equals(json.opt("view"))
                || !(json.opt("layer") instanceof String layer) || !(json.opt("revision") instanceof Number revision)
                || revision.longValue() <= 0 || revision.longValue() > 9_007_199_254_740_991L
                || revision.doubleValue() != revision.longValue()) return null;
            JSONArray controls = json.optJSONArray("controls");
            if (controls == null || controls.length() == 0 || controls.length() > 2) return null;
            Set<String> ids = new HashSet<>();
            Set<String> labels = new HashSet<>();
            List<Control> allowed = new ArrayList<>();
            for (int index = 0; index < controls.length(); index++) {
                JSONObject control = controls.optJSONObject(index);
                if (control == null || control.length() != 3 || !(control.opt(ID) instanceof String id)
                    || !(control.opt("role") instanceof String role) || !(control.opt("label") instanceof String label)
                    || id.length() != 36 || !UUID.fromString(id).toString().equals(id) || !ids.add(id) || !labels.add(label)
                    || !allowed(profile.app().id(), layer, role, label)) return null;
                allowed.add(new Control(id, role, label));
            }
            return new Offer(revision.longValue(), layer, List.copyOf(allowed));
        } catch (JSONException | IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean allowed(String view, String layer, String role, String label) {
        return switch (view + "/" + layer) {
            case "notes/notes-list" -> "button".equals(role) && "Notes options".equals(label);
            case "notes/notes-options" -> "button".equals(role) && "New folder".equals(label);
            case "notes/notes-folder-draft" -> ("field".equals(role) && "Folder name".equals(label))
                || ("button".equals(role) && "Cancel".equals(label));
            case "clock/clock-world" -> "button".equals(role) && "Add city".equals(label);
            case "clock/clock-add-city" -> "field".equals(role) && "Search cities".equals(label);
            default -> false;
        };
    }

    public static int inputLimit(Profile profile) {
        return VIEW.equals(profile.app().id()) ? 40 : 4_000;
    }
}
