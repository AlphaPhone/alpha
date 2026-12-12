package ai.alphacompute.alphaphone.overlay;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/** Only a completed reply can bind a proposal to a Files turn. No owner text or file details are retained. */
record AlphaFilesReply(String messageId, Map<String, Authority> actions) {
    enum Authority { REVIEW, DIRECT, CONFLICT }
    enum Mode { NONE, REVIEW, TYPED, SPOKEN }

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    static final AlphaFilesReply EMPTY = new AlphaFilesReply("", Map.of());

    static Mode negotiate(JSONObject metadata, Map<String, Object> headers, boolean sensitive, boolean spoken,
        boolean directEligible) throws JSONException {
        JSONObject voice = metadata == null ? null : metadata.optJSONObject("voiceUi");
        if (voice != null) voice.remove("agentActionMode");
        if (sensitive || headers == null ||
            !(headers.get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES) instanceof String capabilities) ||
            !Arrays.asList(capabilities.split(",")).contains(AlphaHeadlessDeviceActionClient.CAP_FILES_BROWSER_V1)) {
            return Mode.NONE;
        }
        if (!directEligible || voice == null || !"completed-action".equals(voice.opt("viewDelivery"))
            || !(voice.opt("uiClientId") instanceof String id) || !ID.matcher(id).matches()
            || metadata.has("askBeforeActing") || metadata.has("quote")) {
            return spoken ? Mode.NONE : Mode.REVIEW;
        }
        voice.put("agentActionMode", spoken ? "direct-files-only-v1" : "direct-files-v1");
        return spoken ? Mode.SPOKEN : Mode.TYPED;
    }

    static AlphaFilesReply from(JSONObject reply) {
        if (reply == null || reply.has("failureKind") || reply.has("error") || reply.has("cutOffEffect")
            || (reply.has("type") && !"done".equals(reply.opt("type")))
            || (reply.has("kind") && (!(reply.opt("kind") instanceof JSONObject kind) || !"Answered".equals(kind.opt("tag"))))
            || !(reply.opt("userMessageId") instanceof String message) || !ID.matcher(message).matches()) return EMPTY;
        var results = reply.optJSONArray("actionResults");
        if (results == null || results.length() == 0) return EMPTY;
        var actions = new LinkedHashMap<String, Authority>();
        for (int i = 0; i < results.length(); i++) {
            var item = results.optJSONObject(i);
            if (item == null || !"PROPOSE_DEVICE_ACTION".equals(item.opt("action"))) continue;
            var data = item.optJSONObject("data");
            if (data == null || !(data.opt("proposalId") instanceof String id) || !ID.matcher(id).matches()) continue;
            actions.merge(id, authority(data), (left, right) -> left == right ? left : Authority.CONFLICT);
        }
        return new AlphaFilesReply(message, Map.copyOf(actions));
    }

    private static Authority authority(JSONObject data) {
        if (!"pending".equals(data.opt("state")) || !Boolean.FALSE.equals(data.opt("executed"))) return Authority.CONFLICT;
        if (Boolean.TRUE.equals(data.opt("approvalRequired")) && Boolean.TRUE.equals(data.opt("awaitingUserInput"))
            && off(data, "directRequest") && off(data, "awaitingDeviceExecution")) return Authority.REVIEW;
        if (Boolean.FALSE.equals(data.opt("approvalRequired")) && Boolean.TRUE.equals(data.opt("directRequest"))
            && Boolean.TRUE.equals(data.opt("awaitingDeviceExecution")) && off(data, "awaitingUserInput")) return Authority.DIRECT;
        return Authority.CONFLICT;
    }

    private static boolean off(JSONObject data, String key) {
        return !data.has(key) || Boolean.FALSE.equals(data.opt(key));
    }
}
