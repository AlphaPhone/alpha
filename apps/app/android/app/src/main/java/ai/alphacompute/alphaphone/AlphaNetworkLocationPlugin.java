// spec/app/platform/index.md, "Story: Reach the phone's native capabilities"
package ai.alphacompute.alphaphone;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.SystemClock;
import android.telephony.CellIdentityGsm;
import android.telephony.CellIdentityLte;
import android.telephony.CellIdentityWcdma;
import android.telephony.CellInfo;
import android.telephony.CellInfoGsm;
import android.telephony.CellInfoLte;
import android.telephony.CellInfoWcdma;
import android.telephony.TelephonyManager;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;

@CapacitorPlugin(name="AlphaNetworkLocation")
public final class AlphaNetworkLocationPlugin extends Plugin {
 private static final long FRESH_SCAN_MS=120_000;
 private static final long SCAN_WAIT_MS=1_500;
 /** The page takes a position up to an hour old; the minute less is for the lookup that follows this check. */
 static final long LAST_KNOWN_MAX_AGE_MS=59L*60L*1000L;
 static final float LAST_KNOWN_MAX_ACCURACY_METERS=500f;
 static final double COARSE_IP_ACCURACY_METERS=5_000d;
 static final double NO_RADIO_ACCURACY_METERS=1_000d;
 private final ExecutorService worker=Executors.newSingleThreadExecutor();

 static boolean hasLocationPermission(Context context){
  return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
   ||context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED;
 }

 /** Latitude, longitude, accuracy in meters and the wall-clock time the fix was taken, or null. */
 static double[] lastKnownPreciseFix(Context context,LocationManager location){
  if(context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)return null;
  if(location==null||!location.isLocationEnabled())return null;
  String[] providers=Build.VERSION.SDK_INT>=Build.VERSION_CODES.S
   ?new String[]{LocationManager.FUSED_PROVIDER,LocationManager.GPS_PROVIDER}
   :new String[]{LocationManager.GPS_PROVIDER};
  Location best=null;
  long bestAgeMs=Long.MAX_VALUE;
  long nowElapsedNanos=SystemClock.elapsedRealtimeNanos();
  long nowWallMs=System.currentTimeMillis();
  for(String provider:providers){
   Location candidate;
   try{candidate=location.getLastKnownLocation(provider);}catch(RuntimeException unavailable){continue;}
   if(candidate==null)continue;
   double lat=candidate.getLatitude(),lng=candidate.getLongitude();
   if(!Double.isFinite(lat)||!Double.isFinite(lng)||lat<-90d||lat>90d||lng<-180d||lng>180d)continue;
   if(lat==0d&&lng==0d)continue;
   float acc=candidate.hasAccuracy()?candidate.getAccuracy():0f;
   if(!Float.isFinite(acc)||acc<=0f||acc>LAST_KNOWN_MAX_ACCURACY_METERS)continue;
   long ageMs;
   if(candidate.getElapsedRealtimeNanos()>0L)ageMs=(nowElapsedNanos-candidate.getElapsedRealtimeNanos())/1_000_000L;
   else if(candidate.getTime()>0L)ageMs=nowWallMs-candidate.getTime();
   else continue;
   if(ageMs<-60_000L||ageMs>LAST_KNOWN_MAX_AGE_MS)continue;
   if(best==null||ageMs<bestAgeMs){best=candidate;bestAgeMs=ageMs;}
  }
  if(best==null)return null;
  return new double[]{best.getLatitude(),best.getLongitude(),Math.max(best.getAccuracy(),100d),nowWallMs-Math.max(0L,bestAgeMs)};
 }

 static boolean preferLastKnownOverNetwork(double[] networkFix,boolean queryUsable,double[] lastKnownFix){
  if(lastKnownFix==null)return false;
  if(networkFix==null)return true;
  double networkAccuracy=networkFix[2];
  if(!queryUsable&&networkAccuracy>NO_RADIO_ACCURACY_METERS)return true;
  return networkAccuracy>COARSE_IP_ACCURACY_METERS;
 }

 private static void resolveFix(PluginCall call,double[] fix,long takenAt,String fingerprint,NetworkLocationQuery query){
  JSObject result=new JSObject();
  result.put("latitude",fix[0]);result.put("longitude",fix[1]);result.put("accuracy",fix[2]);
  result.put("timestamp",takenAt);result.put("fingerprint",fingerprint);
  result.put("wifi",query.wifi.size());result.put("cells",query.cells.size());
  call.resolve(result);
 }

 @PluginMethod public void locate(PluginCall call){
  PluginWorkers.submit(worker,()->run(call),()->call.reject("Network location is unavailable","unavailable"));
 }

 private void run(PluginCall call){
  Context context=getContext();
  if(!hasLocationPermission(context)){call.reject("Location permission is not granted","permission-denied");return;}
  LocationManager location=context.getSystemService(LocationManager.class);
  if(location==null||!location.isLocationEnabled()){call.reject("Device location is off","location-off");return;}
  NetworkLocationQuery query=new NetworkLocationQuery();
  try{addWifi(context,query);}catch(RuntimeException unavailable){}
  try{addCells(context,query);}catch(RuntimeException unavailable){}
  boolean queryUsable=query.usable();
  if(!queryUsable)query=new NetworkLocationQuery();
  String fingerprint=queryUsable?Integer.toHexString(query.fingerprint().hashCode()):"";
  if(Thread.currentThread().isInterrupted()){call.reject("Network location was stopped","unavailable");return;}
  if(!hasLocationPermission(context)){call.reject("Location permission is not granted","permission-denied");return;}
  if(!location.isLocationEnabled()){call.reject("Device location is off","location-off");return;}
  if(!fingerprint.isEmpty()&&fingerprint.equals(call.getString("unchangedFrom",""))){JSObject same=new JSObject();same.put("unchanged",true);same.put("fingerprint",fingerprint);call.resolve(same);return;}
  double[] lastKnown=lastKnownPreciseFix(context,location);
  HttpsURLConnection connection=null;
  try{
   connection=(HttpsURLConnection)new URL(NetworkLocationQuery.ENDPOINT).openConnection();
   connection.setRequestMethod("POST");connection.setConnectTimeout(5000);connection.setReadTimeout(8000);
   connection.setUseCaches(false);connection.setInstanceFollowRedirects(false);connection.setDoOutput(true);
   connection.setRequestProperty("Content-Type","application/json");connection.setRequestProperty("User-Agent",NetworkLocationQuery.USER_AGENT);
   byte[] body=query.json().getBytes(StandardCharsets.UTF_8);
   connection.setFixedLengthStreamingMode(body.length);
   try(OutputStream out=connection.getOutputStream()){out.write(body);}
   int status=connection.getResponseCode();
   if(status==404){
    if(lastKnown!=null){resolveFix(call,lastKnown,(long)lastKnown[3],"",query);return;}
    call.reject("No position is known for these signals","not-found");return;
   }
   if(status!=200){
    if(lastKnown!=null){resolveFix(call,lastKnown,(long)lastKnown[3],"",query);return;}
    call.reject("Network location service answered "+status,"unavailable");return;
   }
   double[] fix;
   try(InputStream in=connection.getInputStream()){fix=NetworkLocationQuery.parse(read(in));}
   if(preferLastKnownOverNetwork(fix,queryUsable,lastKnown)){resolveFix(call,lastKnown,(long)lastKnown[3],"",query);return;}
   if(fix==null){call.reject("Network location answer was not usable","invalid-response");return;}
   resolveFix(call,fix,System.currentTimeMillis(),fingerprint,query);
  }catch(Exception failed){
   if(lastKnown!=null){resolveFix(call,lastKnown,(long)lastKnown[3],"",query);return;}
   call.reject("Network location service is unreachable","unavailable");
  }
  finally{if(connection!=null)connection.disconnect();}
 }

 private static String read(InputStream in)throws java.io.IOException{
  ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buffer=new byte[1024];int n;
  while((n=in.read(buffer))>0){out.write(buffer,0,n);if(out.size()>4096)break;}
  return out.toString("UTF-8");
 }

 void addWifi(Context context,NetworkLocationQuery query){
  if(context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED||context.checkSelfPermission(Manifest.permission.ACCESS_WIFI_STATE)!=PackageManager.PERMISSION_GRANTED)return;
  WifiManager wifi=context.getApplicationContext().getSystemService(WifiManager.class);
  if(wifi==null)return;
  List<ScanResult> results=wifi.getScanResults();
  long now=SystemClock.elapsedRealtime();
  boolean fresh=false;
  for(ScanResult result:results){
   long age=now-result.timestamp/1000;
   if(age<FRESH_SCAN_MS)fresh=true;
   if(age>FRESH_SCAN_MS*3)continue;
   @SuppressWarnings("deprecation") String ssid=result.SSID;
   query.addWifi(result.BSSID,ssid,result.level,age);
  }
  if(!fresh&&!query.usable()&&(wifi.isWifiEnabled()||wifi.isScanAlwaysAvailable())){
   CountDownLatch done=new CountDownLatch(1);
   BroadcastReceiver receiver=new BroadcastReceiver(){@Override public void onReceive(Context c,Intent i){done.countDown();}};
   context.registerReceiver(receiver,new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),Context.RECEIVER_NOT_EXPORTED);
   try{
    @SuppressWarnings("deprecation") boolean started=wifi.startScan();
    if(started)done.await(SCAN_WAIT_MS,TimeUnit.MILLISECONDS);
   }catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
   finally{context.unregisterReceiver(receiver);}
   results=wifi.getScanResults();now=SystemClock.elapsedRealtime();
   for(ScanResult result:results){
    long age=now-result.timestamp/1000;
    if(age>FRESH_SCAN_MS*3)continue;
    @SuppressWarnings("deprecation") String ssid=result.SSID;
    query.addWifi(result.BSSID,ssid,result.level,age);
   }
  }
 }

 private void addCells(Context context,NetworkLocationQuery query){
  if(context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)return;
  TelephonyManager telephony=context.getSystemService(TelephonyManager.class);
  if(telephony==null)return;
  List<CellInfo> cells=telephony.getAllCellInfo();
  if(cells==null)return;
  for(CellInfo info:cells){
   if(info instanceof CellInfoLte){
    CellIdentityLte id=((CellInfoLte)info).getCellIdentity();
    query.addCell("lte",number(id.getMccString()),number(id.getMncString()),id.getTac(),id.getCi(),((CellInfoLte)info).getCellSignalStrength().getDbm());
   }else if(info instanceof CellInfoWcdma){
    CellIdentityWcdma id=((CellInfoWcdma)info).getCellIdentity();
    query.addCell("wcdma",number(id.getMccString()),number(id.getMncString()),id.getLac(),id.getCid(),((CellInfoWcdma)info).getCellSignalStrength().getDbm());
   }else if(info instanceof CellInfoGsm){
    CellIdentityGsm id=((CellInfoGsm)info).getCellIdentity();
    query.addCell("gsm",number(id.getMccString()),number(id.getMncString()),id.getLac(),id.getCid(),((CellInfoGsm)info).getCellSignalStrength().getDbm());
   }
  }
 }
 private static int number(String value){try{return value==null?-1:Integer.parseInt(value);}catch(NumberFormatException invalid){return -1;}}

 @Override protected void handleOnDestroy(){worker.shutdownNow();}
}
