// spec/app/platform/index.md, "Story: Know roughly where my phone is without GPS"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.SystemClock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLocationManager;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowWifiManager;

/** Verifies AlphaNetworkLocationPlugin coarse-permission support and cached Wi-Fi scan fast path. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class AlphaNetworkLocationPluginTest {
 private static Context withPermissions(Set<String> granted) {
  return new ContextWrapper(RuntimeEnvironment.getApplication()) {
   @Override public int checkSelfPermission(String permission) {
    return granted.contains(permission) ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
   }
   @Override public Context getApplicationContext() {
    return this;
   }
  };
 }

 @SuppressWarnings("deprecation")
 private static ScanResult scanResult(String bssid, String ssid, int level, long ageMs) {
  ScanResult result = new ScanResult();
  result.BSSID = bssid;
  result.SSID = ssid;
  result.level = level;
  result.timestamp = Math.max(0L, SystemClock.elapsedRealtime() - ageMs) * 1000L;
  return result;
 }

 @Test public void acceptsFineOrCoarseLocationPermissionAndRejectsNeither() {
  assertTrue(AlphaNetworkLocationPlugin.hasLocationPermission(withPermissions(Set.of(Manifest.permission.ACCESS_FINE_LOCATION))));
  assertTrue(AlphaNetworkLocationPlugin.hasLocationPermission(withPermissions(Set.of(Manifest.permission.ACCESS_COARSE_LOCATION))));
  assertFalse(AlphaNetworkLocationPlugin.hasLocationPermission(withPermissions(Set.of())));
 }

 @Test public void reusesRecentCachedWifiScanWithoutBlockingOnStartScan() {
  ShadowSystemClock.advanceBy(Duration.ofMillis(600_000L));
  Context base = RuntimeEnvironment.getApplication();
  WifiManager wifi = base.getSystemService(WifiManager.class);
  ShadowWifiManager shadowWifi = Shadows.shadowOf(wifi);
  shadowWifi.setWifiState(WifiManager.WIFI_STATE_ENABLED);
  shadowWifi.setScanResults(List.of(
   scanResult("a0:b1:c2:d3:e4:f5", "CafeWifi", -60, 180_000L),
   scanResult("a0:b1:c2:d3:e4:f6", "LobbyWifi", -68, 180_000L)
  ));
  AtomicInteger registeredReceivers = new AtomicInteger();
  Context context = new ContextWrapper(base) {
   @Override public int checkSelfPermission(String permission) {
    return PackageManager.PERMISSION_GRANTED;
   }
   @Override public Context getApplicationContext() {
    return this;
   }
   @Override public android.content.Intent registerReceiver(android.content.BroadcastReceiver receiver, android.content.IntentFilter filter, int flags) {
    registeredReceivers.incrementAndGet();
    return super.registerReceiver(receiver, filter, flags);
   }
  };
  NetworkLocationQuery query = new NetworkLocationQuery();
  new AlphaNetworkLocationPlugin().addWifi(context, query);
  assertTrue(query.usable());
  assertEquals(2, query.wifi.size());
  assertEquals(0, registeredReceivers.get());
 }

 private static Location gpsFix(double lat, double lng, float accuracyMeters, long ageMs) {
  Location loc = new Location(LocationManager.GPS_PROVIDER);
  loc.setLatitude(lat);
  loc.setLongitude(lng);
  loc.setAccuracy(accuracyMeters);
  loc.setTime(System.currentTimeMillis() - ageMs);
  loc.setElapsedRealtimeNanos(Math.max(1L, SystemClock.elapsedRealtimeNanos() - ageMs * 1_000_000L));
  return loc;
 }

 @Test public void readsRecentPreciseLastKnownGpsFixOnlyWithFinePermissionAndLocationEnabled() {
  ShadowSystemClock.advanceBy(Duration.ofHours(20));
  Context base = RuntimeEnvironment.getApplication();
  LocationManager lm = base.getSystemService(LocationManager.class);
  ShadowLocationManager shadowLm = Shadows.shadowOf(lm);
  shadowLm.setLocationEnabled(true);
  shadowLm.setLastKnownLocation(LocationManager.GPS_PROVIDER, gpsFix(37.907539, -121.603214, 65.8f, 60_000L));

  double[] fineFix = AlphaNetworkLocationPlugin.lastKnownPreciseFix(withPermissions(Set.of(Manifest.permission.ACCESS_FINE_LOCATION)), lm);
  assertNotNull(fineFix);
  assertEquals(37.907539, fineFix[0], 1e-6);
  assertEquals(-121.603214, fineFix[1], 1e-6);
  assertEquals(100.0, fineFix[2], 1e-6);
  assertEquals("a fix a minute old says so", System.currentTimeMillis() - 60_000d, fineFix[3], 5_000d);

  assertNull(AlphaNetworkLocationPlugin.lastKnownPreciseFix(withPermissions(Set.of(Manifest.permission.ACCESS_COARSE_LOCATION)), lm));

  shadowLm.setLocationEnabled(false);
  assertNull(AlphaNetworkLocationPlugin.lastKnownPreciseFix(withPermissions(Set.of(Manifest.permission.ACCESS_FINE_LOCATION)), lm));
 }

 @Test public void ignoresStaleOrCoarseLastKnownGpsFixes() {
  ShadowSystemClock.advanceBy(Duration.ofHours(100));
  Context base = RuntimeEnvironment.getApplication();
  LocationManager lm = base.getSystemService(LocationManager.class);
  ShadowLocationManager shadowLm = Shadows.shadowOf(lm);
  shadowLm.setLocationEnabled(true);
  Context fine = withPermissions(Set.of(Manifest.permission.ACCESS_FINE_LOCATION));

  shadowLm.setLastKnownLocation(LocationManager.GPS_PROVIDER, gpsFix(37.907539, -121.603214, 1200f, 60_000L));
  assertNull(AlphaNetworkLocationPlugin.lastKnownPreciseFix(fine, lm));

  shadowLm.setLastKnownLocation(LocationManager.GPS_PROVIDER, gpsFix(37.907539, -121.603214, 25f, Duration.ofHours(1).toMillis()));
  assertNull(AlphaNetworkLocationPlugin.lastKnownPreciseFix(fine, lm));
 }

 @Test public void prefersLastKnownFixOverCoarseIpOrMissingNetworkAnswerButKeepsAccurateRadioFix() {
  double[] discoveryBay = new double[]{37.907539, -121.603214, 100.0};
  double[] richmondIp = new double[]{37.9358, -122.3477, 25_000.0};
  double[] noRadioCity = new double[]{37.9358, -122.3477, 2_500.0};
  double[] sfWifiFix = new double[]{37.7749, -122.4194, 120.0};

  assertTrue(AlphaNetworkLocationPlugin.preferLastKnownOverNetwork(richmondIp, true, discoveryBay));
  assertTrue(AlphaNetworkLocationPlugin.preferLastKnownOverNetwork(richmondIp, false, discoveryBay));
  assertTrue(AlphaNetworkLocationPlugin.preferLastKnownOverNetwork(noRadioCity, false, discoveryBay));
  assertTrue(AlphaNetworkLocationPlugin.preferLastKnownOverNetwork(null, true, discoveryBay));
  assertFalse(AlphaNetworkLocationPlugin.preferLastKnownOverNetwork(sfWifiFix, true, discoveryBay));
  assertFalse(AlphaNetworkLocationPlugin.preferLastKnownOverNetwork(richmondIp, false, null));
 }
}
