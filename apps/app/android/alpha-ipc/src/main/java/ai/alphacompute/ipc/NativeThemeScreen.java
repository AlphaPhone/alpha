package ai.alphacompute.ipc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

public final class NativeThemeScreen {
    public static final String TITLE = "Themes & navigation";
    public static final String CHOICES = "ai.alphacompute.settings.visible-theme-choices";

    private static final int MAX_CHOICES = 9;
    private static final Pattern LABEL = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} &'-]{0,63}");

    public record Choice(String label, boolean selected) {}

    private NativeThemeScreen() {}

    public static String[] encode(List<Choice> choices) {
        return choices.stream().map(choice -> (choice.selected() ? "+" : "-") + choice.label()).toArray(String[]::new);
    }

    public static List<Choice> decode(Object encoded) {
        if (!(encoded instanceof String[] choices) || choices.length > MAX_CHOICES) return null;
        Set<String> seen = new HashSet<>();
        List<Choice> decoded = new ArrayList<>(choices.length);
        for (String choice : choices) {
            if (choice == null || choice.length() < 2 || choice.length() > 65) return null;
            char state = choice.charAt(0);
            String label = choice.substring(1);
            if ((state != '+' && state != '-') || !LABEL.matcher(label).matches() || !seen.add(label)) return null;
            decoded.add(new Choice(label, state == '+'));
        }
        return List.copyOf(decoded);
    }
}
