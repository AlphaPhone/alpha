package ai.alphacompute.ipc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class NativeSettingsScreen {
    public static final String CHOICES = "ai.alphacompute.settings.visible-theme-choices";
    public static final String SMART_BUNDLES = "Smart bundles";
    public static final String NOTIFICATION_SUMMARIES = "Notification summaries";

    private static final int MAX_CHOICES = 9;
    private static final Set<String> LOCAL_THEMES = Set.of(
        "Material You", "Ink Dark", "Crisp Light", "Tokyo Night", "Gruvbox", "Catppuccin", "Everforest"
    );
    private static final Set<String> NAVIGATION_MODES = Set.of("Stock Android gestures", "Focused Home & Back");
    private static final Set<String> SUMMARY_MODES = Set.of(
        "Local Gemma + Eliza Cloud", "On-device Gemma only", "Eliza Cloud fallback"
    );

    public record Choice(String label, boolean selected) {}

    public enum Panel {
        THEMES("settings-os-themes", "Themes & navigation"),
        NOTIFICATIONS("settings-os-notifications", "Notifications");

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
            };
        }

        public boolean admitsPress(String label) {
            return switch (this) {
                case THEMES -> LOCAL_THEMES.contains(label);
                case NOTIFICATIONS -> SMART_BUNDLES.equals(label);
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
