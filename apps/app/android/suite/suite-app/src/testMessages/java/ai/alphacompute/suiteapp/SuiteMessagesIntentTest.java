package ai.alphacompute.suiteapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.eliza.plugins.messages.SmsRoleConfiguration;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.ServiceWorkerWebSettings;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import org.json.JSONArray;
import org.json.JSONException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowWebView;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = SuiteMessagesIntentTest.ServiceWorkers.class)
public final class SuiteMessagesIntentTest {
    private ActivityController<SuiteAppActivity> messages;

    @Before public void installWebView() {
        PackageInfo webView = new PackageInfo();
        webView.packageName = "com.google.android.webview";
        webView.versionName = "140.0.0.0";
        ShadowWebView.setCurrentWebViewPackage(webView);
    }

    @After public void close() { if (messages != null) messages.destroy(); }

    // spec/app/messages/index.md, "A current Android text request opens New only when its saved draft is empty"
    @Test public void anAcknowledgedTextRequestDoesNotReturnWithTheRestoredActivity() throws Exception {
        messages = Robolectric.buildActivity(SuiteAppActivity.class, textRequest()).create();
        JSObject draft = read("smsDraftPending");
        assertEquals(new JSONArray("[\"5551234567\"]").toString(), draft.getJSONArray("recipients").toString());
        assertEquals("On my way", draft.getString("body"));
        telephony().acknowledgeSmsDraft(new Call(new JSObject().put("token", draft.getString("token"))));
        assertFalse(read("smsDraftPending").has("token"));

        messages.destroy();
        messages = Robolectric.buildActivity(SuiteAppActivity.class, textRequest()).create(new Bundle());
        assertFalse(read("smsDraftPending").has("token"));
        messages.newIntent(textRequest());
        assertTrue(read("smsDraftPending").has("token"));
        messages.newIntent(new Intent(Intent.ACTION_SENDTO, Uri.parse("sms:+15555550100?body=Tom%20%26+Ana")));
        assertEquals("Tom & Ana", read("smsDraftPending").getString("body"));
    }

    // spec/app/messages/index.md, "A message notification opens its exact conversation once access is available"
    @Test public void aNotificationTapNamesItsConversationWithTheTokenThePageAccepts() throws Exception {
        messages = Robolectric.buildActivity(SuiteAppActivity.class, new Intent(Intent.ACTION_MAIN)).create();
        messages.newIntent(new Intent(RuntimeEnvironment.getApplication(), SuiteAppActivity.class)
            .setAction(Intent.ACTION_MAIN).putExtra(SmsRoleConfiguration.EXTRA_THREAD_ID, "thread:7"));
        JSObject notice = read("smsNoticePending");
        assertEquals("thread:7", notice.getString("threadId"));
        assertTrue(notice.getString("token").matches("\\d{1,19}"));
        telephony().acknowledgeSmsNotice(new Call(new JSObject().put("token", notice.getString("token"))));
        assertFalse(read("smsNoticePending").has("token"));
    }

    private static Intent textRequest() {
        return new Intent(RuntimeEnvironment.getApplication(), SuiteAppActivity.class).setAction(Intent.ACTION_SENDTO)
            .setData(Uri.parse("smsto:(555)%20123-4567")).putExtra("sms_body", "On my way");
    }

    private SuiteTelephonyPlugin telephony() {
        return (SuiteTelephonyPlugin) messages.get().getBridge().getPlugin("ElizaTelephony").getInstance();
    }

    private JSObject read(String method) throws JSONException {
        Call call = new Call(new JSObject());
        if ("smsDraftPending".equals(method)) telephony().smsDraftPending(call);
        else telephony().smsNoticePending(call);
        return call.answer;
    }

    /** Robolectric has no web view provider for the service workers Capacitor configures. */
    @Implements(ServiceWorkerController.class)
    public static final class ServiceWorkers {
        @Implementation protected static ServiceWorkerController getInstance() {
            return new ServiceWorkerController() {
                @Override public ServiceWorkerWebSettings getServiceWorkerWebSettings() { return null; }

                @Override public void setServiceWorkerClient(ServiceWorkerClient client) {}
            };
        }
    }

    private static final class Call extends PluginCall {
        private JSObject answer;

        Call(JSObject data) { super(null, "ElizaTelephony", "test", "test", data); }

        @Override public void resolve(JSObject data) { answer = data; }

        @Override public void resolve() { answer = new JSObject(); }
    }
}
