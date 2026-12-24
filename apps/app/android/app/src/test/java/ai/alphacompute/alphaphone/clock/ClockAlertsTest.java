// spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
package ai.alphacompute.alphaphone.clock;

import static org.junit.Assert.assertEquals;

import java.time.Instant;
import java.util.TimeZone;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class ClockAlertsTest {
 private final TimeZone zone = TimeZone.getDefault();

 @After public void restoreZone() { TimeZone.setDefault(zone); }

 @Test public void aDailyAlarmRingsAsMuchLaterAsTheClocksSkipAndOnceWhenTheyRepeat() throws Exception {
  TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
  assertEquals("2:30 is skipped and rings at 3:30", Instant.parse("2027-03-14T07:30:00Z"), next(2, 30, "2027-03-13T07:30:00Z"));
  assertEquals("the day after rings at 2:30 again", Instant.parse("2027-03-15T06:30:00Z"), next(2, 30, "2027-03-14T07:30:00Z"));
  assertEquals("1:30 comes twice and rings the first time", Instant.parse("2027-11-07T05:30:00Z"), next(1, 30, "2027-11-06T05:30:00Z"));
 }

 private static Instant next(int hour, int minute, String after) throws Exception {
  JSONObject alarm = new JSONObject().put("kind", "alarm").put("id", 1).put("at", 1).put("ringing", false).put("title", "")
   .put("vibrate", false).put("hour", hour).put("minute", minute).put("daysMask", 127);
  Class<?> type = Class.forName(ClockAlerts.class.getName() + "$Alert");
  Object alert = ReflectionHelpers.callStaticMethod(type, "parse", ClassParameter.from(JSONObject.class, alarm));
  long next = ReflectionHelpers.callInstanceMethod(alert, "nextWallTime",
   ClassParameter.from(long.class, Instant.parse(after).toEpochMilli()));
  return Instant.ofEpochMilli(next);
 }
}
