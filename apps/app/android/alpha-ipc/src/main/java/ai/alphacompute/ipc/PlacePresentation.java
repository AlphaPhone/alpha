package ai.alphacompute.ipc;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Display labels only. The original place remains the destination for every action. */
public final class PlacePresentation {
    private PlacePresentation() {}

    private static final Pattern COORDINATES = Pattern.compile("[+-]?\\d{1,2}(?:\\.\\d+)?\\s*,\\s*[+-]?\\d{1,3}(?:\\.\\d+)?");
    private static final Pattern NUMBER = Pattern.compile("\\d+\\p{L}?(?:[-/]\\d+)?");
    private static final Pattern UNIT = Pattern.compile(
        "(?i)(?:#\\s*\\S+|(?:shop|store|unit|suite|ste\\.?|floor|fl\\.?|kiosk|stall|room|apt\\.?)\\s+#?\\S+|\\d+(?:st|nd|rd|th) floor)"
    );

    public static String shortAddress(String name, String address) {
        var parts = addressParts(name, address);
        if (parts.isEmpty()) return "";
        if (parts.size() > 1 && (isUnit(parts.get(0)) || isUnit(parts.get(1)))) {
            return parts.get(0) + ", " + parts.get(1);
        }
        return parts.get(0);
    }

    public static String fullAddress(String name, String address) {
        return String.join(", ", addressParts(name, address));
    }

    private static boolean isUnit(String part) {
        return UNIT.matcher(part).matches();
    }

    private static List<String> addressParts(String name, String address) {
        if (address == null || address.isBlank()) return List.of();
        String place = name == null ? "" : name.trim();
        String raw = address.trim();
        if (raw.equalsIgnoreCase(place)) return List.of();
        if (COORDINATES.matcher(raw).matches()) return List.of(raw);
        var parts = new ArrayList<String>();
        for (String component : raw.split(",")) {
            String part = component.trim();
            if (part.isEmpty() || (parts.isEmpty() && part.equalsIgnoreCase(place))) continue;
            parts.add(part);
        }
        int street = !parts.isEmpty() && isUnit(parts.get(0)) ? 1 : 0;
        if (parts.size() > street + 1 && NUMBER.matcher(parts.get(street)).matches()) {
            String road = parts.get(street + 1);
            if (!isUnit(road) && road.codePoints().anyMatch(Character::isLetter)) {
                parts.set(street, parts.get(street) + " " + road);
                parts.remove(street + 1);
            }
        }
        if (!parts.isEmpty() && parts.get(0).equalsIgnoreCase(place)) parts.remove(0);
        return parts;
    }

    public static String searchTitle(String query, String near) {
        String what = query.isBlank() ? "Places" : Character.toUpperCase(query.charAt(0)) + query.substring(1);
        if (near.isBlank()) return query.isBlank() ? "Nearby places" : what;
        if ((" " + what.toLowerCase(Locale.ROOT) + " ").contains(" " + near.toLowerCase(Locale.ROOT) + " ")) return what;
        return what + " near " + near;
    }
}
