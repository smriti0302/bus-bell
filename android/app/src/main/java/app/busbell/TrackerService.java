package app.busbell;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.format.DateFormat;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.Date;
import java.util.Scanner;
import org.json.JSONObject;

/**
 * Follows your position while you travel. It never makes a sound itself: after every location fix it
 * moves one system alarm to "arrival time minus your notice". If GPS drops out, or the phone kills
 * this service, that alarm is still set and still rings.
 */
public class TrackerService extends Service implements LocationListener {
    static final String ACTION_CANCEL = "cancel";
    private static final String CHANNEL = "tracking";
    private static final int NOTIFICATION_ID = 1;
    private static final long NO_FIX_LIMIT_MS = 5 * 60 * 1000;
    private static final long GOOGLE_EVERY_MS = 2 * 60 * 1000;

    // Read by the plugin so the screen can show progress.
    static volatile boolean running, offRoute;
    static volatile String destName = "", problem = "";
    static volatile double etaSeconds = -1, remainingM = -1;
    static volatile long ringAt, lastFixAt;
    static volatile int leadMin;

    private HandlerThread thread;
    private LocationManager locations;
    private PowerManager.WakeLock wakeLock;
    private Eta eta;
    private double destLat, destLng;
    private String style = "alarm", mapsKey = "", shownText = "";
    private long lastGpsAt, googleAskedAt, googleArrivalAt;
    private volatile boolean handedOver;

    static synchronized void cancelTrip(Context c) {
        running = false; // a fix still being worked on must not set the alarm again
        c.getSystemService(AlarmManager.class).cancel(ringIntent(c, "", "alarm", 0));
        c.stopService(new Intent(c, TrackerService.class));
    }

    /** Sets (or moves) the one alarm. mins is what the alarm screen says; -1 means location never arrived. */
    static void scheduleRing(Context c, long when, String name, String style, int mins) {
        PendingIntent show = PendingIntent.getActivity(
            c, 2, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        c.getSystemService(AlarmManager.class)
            .setAlarmClock(new AlarmManager.AlarmClockInfo(when, show), ringIntent(c, name, style, mins));
    }

    private static PendingIntent ringIntent(Context c, String name, String style, int mins) {
        Intent i = new Intent(c, RingService.class)
            .putExtra("name", name).putExtra("style", style).putExtra("mins", mins);
        return PendingIntent.getForegroundService(
            c, 1, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_CANCEL.equals(intent.getAction())) {
            cancelTrip(this);
            return START_NOT_STICKY;
        }
        stopUpdates(); // in case a trip was already running

        destName = intent.getStringExtra("name");
        destLat = intent.getDoubleExtra("lat", 0);
        destLng = intent.getDoubleExtra("lng", 0);
        leadMin = intent.getIntExtra("lead", 10);
        style = intent.getStringExtra("style");
        mapsKey = intent.getStringExtra("mapsKey");
        eta = new Eta(destLat, destLng, intent.getDoubleArrayExtra("path"));
        etaSeconds = remainingM = -1;
        lastFixAt = lastGpsAt = googleAskedAt = googleArrivalAt = 0;
        offRoute = handedOver = false;
        problem = shownText = "";
        running = true;

        NotificationChannel ch = new NotificationChannel(CHANNEL, "Trip in progress", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
        startForeground(NOTIFICATION_ID, notification("Finding your location"), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);

        // If no location ever arrives, wake the person anyway rather than staying silent.
        ringAt = 0;
        scheduleRing(this, System.currentTimeMillis() + NO_FIX_LIMIT_MS, destName, style, -1);

        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "busbell:trip");
        wakeLock.acquire(6 * 60 * 60 * 1000L);

        thread = new HandlerThread("trip");
        thread.start();
        locations = getSystemService(LocationManager.class);
        try {
            for (String p : new String[] { LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER }) {
                if (locations.getAllProviders().contains(p)) {
                    locations.requestLocationUpdates(p, 5000, 0, this, thread.getLooper());
                }
            }
        } catch (SecurityException e) {
            problem = "Location permission is off";
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onLocationChanged(Location fix) {
        if (handedOver) return;
        long now = System.currentTimeMillis();
        boolean gps = LocationManager.GPS_PROVIDER.equals(fix.getProvider());
        if (fix.getAccuracy() > (gps ? 150 : 400)) return;
        if (SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos() > 60_000_000_000L) return;
        if (gps) lastGpsAt = now;
        else if (now - lastGpsAt < 30_000) return; // GPS is working, ignore rough cell-tower fixes

        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        eta.update(SystemClock.elapsedRealtime() / 1000.0, fix.getLatitude(), fix.getLongitude(), hour);
        double seconds = eta.seconds;
        if (!mapsKey.isEmpty()) {
            if (now - googleAskedAt > GOOGLE_EVERY_MS) {
                googleAskedAt = now;
                askGoogle(fix.getLatitude(), fix.getLongitude());
                now = System.currentTimeMillis();
            }
            if (googleArrivalAt > 0) seconds = Math.max(0, (googleArrivalAt - now) / 1000.0);
        }

        double wait = seconds - leadMin * 60;
        boolean ringNow = wait <= 0 || eta.arrived;
        etaSeconds = seconds;
        remainingM = eta.remainingM;
        offRoute = eta.offRoute;
        lastFixAt = now;
        ringAt = ringNow ? now : now + (long) (wait * 1000);
        synchronized (TrackerService.class) {
            if (!running || handedOver) return;
            handedOver = ringNow;
            scheduleRing(this, ringAt, destName, style, ringNow ? (int) Math.round(seconds / 60) : leadMin);
        }

        String text = "About " + Math.max(1, Math.round(seconds / 60)) + " min away. Rings around "
            + DateFormat.getTimeFormat(this).format(new Date(ringAt));
        if (!text.equals(shownText)) {
            shownText = text;
            getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification(text));
        }
    }

    /** Optional: live-traffic driving time from the Google Routes API, using the person's own key. */
    private void askGoogle(double lat, double lng) {
        HttpURLConnection http = null;
        try {
            String body = "{\"origin\":" + point(lat, lng) + ",\"destination\":" + point(destLat, destLng)
                + ",\"travelMode\":\"DRIVE\",\"routingPreference\":\"TRAFFIC_AWARE\"}";
            http = (HttpURLConnection) new URL("https://routes.googleapis.com/directions/v2:computeRoutes").openConnection();
            http.setConnectTimeout(8000);
            http.setReadTimeout(8000);
            http.setDoOutput(true);
            http.setRequestProperty("Content-Type", "application/json");
            http.setRequestProperty("X-Goog-Api-Key", mapsKey);
            http.setRequestProperty("X-Goog-FieldMask", "routes.duration");
            try (OutputStream out = http.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            if (http.getResponseCode() != 200) throw new Exception("HTTP " + http.getResponseCode());
            try (InputStream in = http.getInputStream(); Scanner s = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
                String duration = new JSONObject(s.next()).getJSONArray("routes").getJSONObject(0).getString("duration");
                double seconds = Double.parseDouble(duration.replace("s", ""));
                googleArrivalAt = System.currentTimeMillis() + (long) (seconds * 1000);
                problem = "";
            }
        } catch (Exception e) {
            googleArrivalAt = 0; // fall back to our own estimate
            problem = "Google traffic is unavailable (" + e.getMessage() + "), so this is the app's own estimate";
        } finally {
            if (http != null) http.disconnect();
        }
    }

    private static String point(double lat, double lng) {
        return "{\"location\":{\"latLng\":{\"latitude\":" + lat + ",\"longitude\":" + lng + "}}}";
    }

    private Notification notification(String text) {
        PendingIntent open = PendingIntent.getActivity(
            this, 3, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent cancel = PendingIntent.getService(
            this, 4, new Intent(this, TrackerService.class).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle(destName)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(new Notification.Action.Builder(null, "Cancel trip", cancel).build())
            .build();
    }

    private void stopUpdates() {
        handedOver = true;
        if (locations != null) locations.removeUpdates(this);
        if (thread != null) thread.quit();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        thread = null;
    }

    @Override
    public void onDestroy() {
        stopUpdates();
        running = false;
        super.onDestroy();
    }

    @Override public void onProviderEnabled(String provider) {
        problem = "";
    }

    @Override public void onProviderDisabled(String provider) {
        if (LocationManager.GPS_PROVIDER.equals(provider)) problem = "Location is switched off on this phone";
    }

    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
