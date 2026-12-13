// spec/app/inbox/index.md, "The owner authorizes Gmail in Google and Inbox checks access on return"; spec/cloud/index.md, "Each return is on the environment's web origin, at the paths Alpha's App Links open, and a Google connection returns to Alpha's own connect return"
package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

public final class AlphaGoogleReturnActivity extends Activity {
    private static final String PREFS = "google-return-visits";
    private static final long LIFETIME_MS = 10 * 60_000L;
    private static final String[] CALLERS = {
        AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, AlphaBillingReturnActivity.NATIVE_INBOX_PACKAGE
    };
    private static final Pattern REQUEST = Pattern.compile("state=([A-Za-z0-9_-]{43})");
    private static final Pattern CALLBACK = Pattern.compile(
        "state=([A-Za-z0-9_-]{43})&result=(?:denied|failed|connected&connectionId=[A-Za-z0-9_-]{1,128})");

    private static String state(Uri uri, boolean callback) {
        if (uri == null || !uri.isHierarchical() || !"https".equals(uri.getScheme())
            || !"/alphaphone/connect/return".equals(uri.getEncodedPath())) return null;
        String host = BuildConfig.CLOUD_APP_LINK_HOST;
        if (!host.equals(uri.getEncodedAuthority()) && !(host + ":443").equals(uri.getEncodedAuthority())) return null;
        if ((callback ? uri.getEncodedQuery() : uri.getEncodedFragment()) != null) return null;
        String fields = callback ? uri.getEncodedFragment() : uri.getEncodedQuery();
        if (fields == null || fields.length() > 256) return null;
        var match = (callback ? CALLBACK : REQUEST).matcher(fields);
        return match.matches() ? match.group(1) : null;
    }

    private static String ticket(String state, int owner, int boot, long at) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] data = (state + ":" + owner + ":" + boot + ":" + at).getBytes(StandardCharsets.US_ASCII);
            return at + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest(data));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static int boot(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    public static Runnable begin(Context context, String caller, int owner, byte[] body) {
        if (body == null || body.length > 16_384) return null;
        try {
            var input = new JSONObject(new String(body, StandardCharsets.UTF_8));
            if (!(input.opt("redirectUrl") instanceof String redirect)) return null;
            return reserve(context, caller, owner, Uri.parse(redirect), boot(context), SystemClock.elapsedRealtime());
        } catch (JSONException | RuntimeException unavailable) {
            return null;
        }
    }

    static synchronized Runnable reserve(Context context, String caller, int owner, Uri uri, int boot, long now) {
        if (boot < 0 || owner <= 0 || !(CALLERS[0].equals(caller) || CALLERS[1].equals(caller))) return null;
        String nonce = state(uri, false);
        if (nonce == null) return null;
        SharedPreferences prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE);
        String visit = ticket(nonce, owner, boot, now);
        String pending = "pending:" + visit;
        if (!prefs.edit().putString(caller, pending).commit()) return null;
        return () -> {
            synchronized (AlphaGoogleReturnActivity.class) {
                if (pending.equals(prefs.getString(caller, null))) prefs.edit().putString(caller, visit).commit();
            }
        };
    }

    static synchronized String consume(Context context, Intent intent, int owner, int boot, long now) {
        if (owner <= 0 || boot < 0 || !Intent.ACTION_VIEW.equals(intent.getAction())
            || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null;
        String nonce = state(intent.getData(), true);
        if (nonce == null) return null;
        var prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE);
        for (String caller : CALLERS) {
            String saved = prefs.getString(caller, "");
            int split = saved.indexOf(':');
            if (split < 1 || saved.startsWith("pending:")) continue;
            long at;
            try {
                at = Long.parseLong(saved.substring(0, split));
            } catch (NumberFormatException malformed) {
                continue;
            }
            if (at < 0 || now < at || now - at >= LIFETIME_MS || !saved.equals(ticket(nonce, owner, boot, at))) continue;
            return prefs.edit().remove(caller).commit() ? caller : null;
        }
        return null;
    }

    static Intent returnIntent(Context context, String target, boolean oobe) {
        Intent intent = AlphaBillingReturnActivity.buildReturnIntent(context, target, oobe);
        if (!oobe && AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE.equals(target)) {
            intent.putExtra(target + ".EXTRA_ROUTE", "account");
        }
        return intent;
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String callerPkg = null;
        try {
            var owner = AlphaAgentCredentials.owner(this);
            if (savedInstanceState == null && owner != null && !owner.device()) {
                callerPkg = consume(this, getIntent(), owner.generation(), boot(this), SystemClock.elapsedRealtime());
            }
        } catch (RuntimeException unavailable) {
            callerPkg = null;
        } finally {
            getIntent().setData(null);
        }
        boolean callerTrusted = callerPkg != null && AlphaIpcContract.hasCoreSignature(this, callerPkg);
        if (BuildConfig.ALPHA_CORE_HEADLESS && !callerTrusted) {
            finish();
            return;
        }
        boolean nativeSettingsInstalled = AlphaIpcContract.hasCoreSignature(
            this,
            AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE
        );
        boolean nativeInboxInstalled = AlphaIpcContract.hasCoreSignature(
            this,
            AlphaBillingReturnActivity.NATIVE_INBOX_PACKAGE
        );
        boolean legacySettingsInstalled = AlphaIpcContract.hasCoreSignature(
            this,
            AlphaBillingReturnActivity.LEGACY_SETTINGS_PACKAGE
        );
        boolean oobeIncomplete = nativeSettingsInstalled && AlphaBillingReturnActivity.isNativeOobeIncomplete(this);
        String target = resolveReturnPackage(
            callerPkg,
            callerTrusted,
            MainActivity.isLive(),
            oobeIncomplete,
            nativeSettingsInstalled,
            nativeInboxInstalled,
            legacySettingsInstalled,
            getPackageName()
        );
        if (target != null && !target.isBlank()) {
            if (callerTrusted && AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE.equals(target)) {
                try {
                    startActivity(returnIntent(this, target, oobeIncomplete));
                } catch (RuntimeException unavailable) {
                    AlphaBillingReturnActivity.bringPackageToFront(this, target);
                }
            } else AlphaBillingReturnActivity.bringPackageToFront(this, target);
        }
        if (getTaskId() == MainActivity.liveTaskId()) finish();
        else finishAndRemoveTask();
        overridePendingTransition(0, 0);
    }

    static String resolveReturnPackage(
        String callerPkg,
        boolean callerTrusted,
        boolean mainLive,
        boolean oobeIncomplete,
        boolean nativeSettingsInstalled,
        boolean nativeInboxInstalled,
        boolean legacySettingsInstalled,
        String corePackage
    ) {
        if (callerPkg != null && !AlphaIpcContract.CORE_PACKAGE.equals(callerPkg) && callerTrusted) {
            return callerPkg;
        }
        if (mainLive) {
            return corePackage;
        }
        if (oobeIncomplete && nativeSettingsInstalled) {
            return AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;
        }
        if (nativeInboxInstalled) {
            return AlphaBillingReturnActivity.NATIVE_INBOX_PACKAGE;
        }
        if (nativeSettingsInstalled) {
            return AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;
        }
        if (legacySettingsInstalled) {
            return AlphaBillingReturnActivity.LEGACY_SETTINGS_PACKAGE;
        }
        return corePackage;
    }
}
