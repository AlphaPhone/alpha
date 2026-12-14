// spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.content.Intent;
import android.net.Uri;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaDialPadActivityTest {
    private static String supplied(String raw) {
        return AlphaDialPadActivity.suppliedNumber(new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + raw)));
    }

    @Test public void dialKeepsEncodedHashAndRejectsFragmentsAndOtherDestinations() {
        assertEquals("", AlphaDialPadActivity.suppliedNumber(new Intent(Intent.ACTION_DIAL)));
        assertEquals("*12#", supplied("*12%23"));
        assertEquals("+5550101", supplied("%2B555-0101;isub=9?foo=bar"));
        for (String bad : List.of("123#456", "123#", "123;ext=456", "123;456", "123?number=456",
            "123%2523", "123%23#456", "123;isub=9;ext=4", "123+456", "123%")) {
            assertNull(bad, supplied(bad));
        }
    }

    @Test public void leadingPlusCountsTowardTheLimitAtHandoffAndAtCallTime() {
        String forty = "+" + "2".repeat(39);
        assertEquals(forty, supplied(forty));
        assertEquals(forty, AlphaDialPadActivity.callableNumber(forty));
        assertNull(supplied(forty + "1"));
        assertEquals("", AlphaDialPadActivity.callableNumber(forty + "1"));
        assertEquals("", AlphaDialPadActivity.callableNumber("555;ext=123"));
        assertEquals("", AlphaDialPadActivity.callableNumber("555+123"));
        assertEquals("", AlphaDialPadActivity.callableNumber(""));
    }
}
