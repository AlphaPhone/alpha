package ai.alphacompute.ipc;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.regex.Pattern;

// spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
public final class AlphaDialHandoff {
    public static final int MAX_DIGITS = 40;
    private static final Pattern SUBADDRESS = Pattern.compile(";isub=[0-9]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern TEXT_PARAMETER = Pattern.compile(
        "(?!(?:ext|extension|postd|isub|phone-context|number|phone|phonenumber|dial|tel)=)[a-z][a-z._-]*=[a-z][a-z._-]*",
        Pattern.CASE_INSENSITIVE);

    private AlphaDialHandoff() {}

    public static String fromEncodedPart(String raw) {
        if (raw == null || raw.indexOf('#') >= 0) return "";
        int query = raw.indexOf('?');
        if (query >= 0) {
            for (String field : raw.substring(query + 1).split("&", -1)) {
                if (!TEXT_PARAMETER.matcher(field).matches()) return "";
            }
            raw = raw.substring(0, query);
        }
        int params = raw.indexOf(';');
        if (params >= 0) {
            if (!SUBADDRESS.matcher(raw.substring(params)).matches()) return "";
            raw = raw.substring(0, params);
        }
        try {
            return dialText(URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8"));
        } catch (IllegalArgumentException | UnsupportedEncodingException invalid) {
            return "";
        }
    }

    public static boolean isDialCharacter(char c) {
        return (c >= '0' && c <= '9') || c == '+' || c == '*' || c == '#';
    }

    public static String dialText(String decoded) {
        StringBuilder number = new StringBuilder(MAX_DIGITS);
        for (int i = 0; i < decoded.length(); i++) {
            char c = decoded.charAt(i);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c) || "().-–‑".indexOf(c) >= 0) continue;
            if (!isDialCharacter(c) || number.length() == MAX_DIGITS) return "";
            if (c == '+' && number.length() > 0 &&
                (number.indexOf("+") >= 0 || "*#".indexOf(number.charAt(number.length() - 1)) < 0)) return "";
            number.append(c);
        }
        return number.toString();
    }
}
