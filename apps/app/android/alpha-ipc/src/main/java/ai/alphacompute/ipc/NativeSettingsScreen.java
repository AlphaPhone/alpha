package ai.alphacompute.ipc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class NativeSettingsScreen {
    public static final String HUB_LAYER = "settings-os-hub";
    public static final String HUB_TITLE = "Alpha OS";
    public static final String UPDATES_LAYER = "settings-os-updates";
    public static final String REFRESH_UPDATE_STATUS = "Refresh update status";
    public static final Map<String, String> OWNER_PAGES = Map.of(
        "settings-os-account", "Account",
        "settings-os-passwords", "Passwords & autofill",
        UPDATES_LAYER, "System updates",
        "settings-os-provider-keys", "AI engine & API keys",
        "settings-os-device-privacy", "Device & privacy"
    );
    public static final String PLAY_BUTTON = "Sandboxed Google Play";
    public static final String RESIDENT_AGENT = "Resident Agent";
    public static final String LOCAL_AI_LAYER = "settings-os-local-ai";
    public static final String LOCAL_AI_TITLE = "Local AI";
    public static final String REFRESH_LOCAL_AI_STATUS = "Refresh local AI status";
    public static final String LOCAL_AI_METERED_LAYER = "settings-os-local-ai-cellular-confirmation";
    public static final String LOCAL_AI_METERED_TITLE = "Cellular download confirmation";
    public static final String LOCAL_AI_METERED_CANCEL = "Cancel";
    public static final String LINUX_TERMINAL_LAYER = "settings-os-linux-terminal";
    public static final String LINUX_TERMINAL_TITLE = "Linux Terminal";
    public static final String LINUX_TERMINAL_BUTTON = "Linux Terminal (AVF)";
    public static final String REFRESH_LINUX_TERMINAL_STATUS = "Refresh status";
    public static final String CHOICES = "ai.alphacompute.settings.visible-theme-choices";
    public static final String SMART_BUNDLES = "Smart bundles";
    public static final String NOTIFICATION_SUMMARIES = "Notification summaries";
    public static final String ACCESSIBILITY_FALLBACK = "Accessibility fallback";
    public static final String PREVIEW_FOCUS = "Preview diff for Focus Mode";
    public static final String PREVIEW_RECORDING = "Preview diff for Recording Mode";
    public static final String CANCEL_PREVIEW = "Cancel";
    public static final String INSTALL_PLAY = "Install Play services";
    public static final String INSTALLING_PLAY = "Installing…";
    public static final String REMOVING_PLAY = "Removing…";
    public static final String INSTALLED_PLAY = "Installed in /data/app";
    public static final String REMOVE_PLAY = "Remove";

    private static final int MAX_CHOICES = 9;
    private static final Set<String> LOCAL_THEMES = Set.of(
        "Material You", "Ink Dark", "Crisp Light", "Tokyo Night", "Gruvbox", "Catppuccin", "Everforest"
    );
    private static final Set<String> NAVIGATION_MODES = Set.of("Stock Android gestures", "Focused Home & Back");
    private static final Set<String> SUMMARY_MODES = Set.of(
        "Local Gemma + Eliza Cloud", "On-device Gemma only", "Eliza Cloud fallback"
    );

    private static final Set<String> EXECUTION_MODES = Set.of("Foreground display", "Background VirtualDisplay");
    private static final Set<String> PROFILE_PREVIEWS = Set.of(PREVIEW_FOCUS, PREVIEW_RECORDING);
    private static final Set<String> PLAY_CONTROLS = Set.of(INSTALL_PLAY, INSTALLING_PLAY, REMOVING_PLAY, INSTALLED_PLAY, REMOVE_PLAY);

    public record Choice(String label, boolean selected) {}

    public enum ProfilePreview {
        FOCUS("focus", "settings-os-focus-preview", "Preview: Focus Mode"),
        RECORDING("recording", "settings-os-recording-preview", "Preview: Recording Mode");

        public final String profileId;
        public final String layer;
        public final String title;

        ProfilePreview(String profileId, String layer, String title) {
            this.profileId = profileId;
            this.layer = layer;
            this.title = title;
        }

        public static ProfilePreview forProfile(String profileId) {
            for (var preview : values()) if (preview.profileId.equals(profileId)) return preview;
            return null;
        }

        public static ProfilePreview at(String layer) {
            for (var preview : values()) if (preview.layer.equals(layer)) return preview;
            return null;
        }
    }

    public enum Panel {
        THEMES("settings-os-themes", "Themes & navigation"),
        NOTIFICATIONS("settings-os-notifications", "Notifications"),
        PHONE_USE("settings-os-phone-use", "Phone Use"),
        SANDBOXED_PLAY("settings-os-sandboxed-play", "Sandboxed Play");

        public final String layer;
        public final String title;

        Panel(String layer, String title) {
            this.layer = layer;
            this.title = title;
        }

        public static Panel at(String layer) {
            for (Panel panel : values()) if (panel.layer.equals(layer)) return panel;
            return null;
        }

        public String role(String label) {
            return switch (this) {
                case THEMES -> LOCAL_THEMES.contains(label) || NAVIGATION_MODES.contains(label) ? "option" : null;
                case NOTIFICATIONS -> SUMMARY_MODES.contains(label) ? "option"
                    : SMART_BUNDLES.equals(label) || NOTIFICATION_SUMMARIES.equals(label) ? "toggle" : null;
                case PHONE_USE -> EXECUTION_MODES.contains(label) ? "option"
                    : ACCESSIBILITY_FALLBACK.equals(label) ? "toggle" : PROFILE_PREVIEWS.contains(label) ? "button" : null;
                case SANDBOXED_PLAY -> PLAY_CONTROLS.contains(label) ? "button" : null;
            };
        }

        public boolean admitsPress(String label) {
            return switch (this) {
                case THEMES -> LOCAL_THEMES.contains(label);
                case NOTIFICATIONS -> SMART_BUNDLES.equals(label);
                case PHONE_USE -> PROFILE_PREVIEWS.contains(label);
                case SANDBOXED_PLAY -> false;
            };
        }
    }

    private NativeSettingsScreen() {}

    public static String[] encode(List<Choice> choices) {
        return choices.stream().map(choice -> (choice.selected() ? "+" : "-") + choice.label()).toArray(String[]::new);
    }

    public static List<Choice> decode(Panel panel, Object encoded) {
        if (!(encoded instanceof String[] choices) || choices.length > MAX_CHOICES) return null;
        Set<String> seen = new HashSet<>();
        List<Choice> decoded = new ArrayList<>(choices.length);
        for (String choice : choices) {
            if (choice == null || choice.length() < 2 || choice.length() > 65) return null;
            char state = choice.charAt(0);
            String label = choice.substring(1);
            if ((state != '+' && state != '-') || panel.role(label) == null || !seen.add(label)) return null;
            decoded.add(new Choice(label, state == '+'));
        }
        return List.copyOf(decoded);
    }
}
