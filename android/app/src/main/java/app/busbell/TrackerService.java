package app.busbell;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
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
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Follows your position while you travel. It never makes a sound itself: after every location fix it
 * moves one system alarm to "arrival time minus your notice". If GPS drops out, or the phone kills
 * this service, that alarm is still set and still rings.
 *
 * With Pro it also warns if the bus leaves its route, and after the ring it keeps watching for a while
 * in case you ride past your stop.
 */
public class TrackerService extends Service implements LocationListener {
    static final String ACTION_CANCEL = "cancel";
    // One system alarm per job, so they never replace each other.
    static final int ALARM_TRIP = 1, ALARM_SNOOZE = 8, ALARM_WARNING = 9;
    private static final String CHANNEL = "tracking";
    private static final int NOTIFICATION_ID = 1;
    private static final long MINUTE = 60 * 1000;
    private static final long NO_FIX_LIMIT_MS = 5 * MINUTE;
    private static final long GOOGLE_EVERY_MS = 2 * MINUTE;
    private static final long WATCH_AFTER_ARRIVING_MS = 15 * MINUTE;
    private static final long WATCH_LONGEST_MS = 40 * MINUTE;

    // Read by the plugin so the screen can show progress.
    static volatile boolean running, offRoute, watching;
    static volatile boolean arrivalRang; // set by RingService when the arrival alarm goes off
    static volatile String destName = "", problem = "";
    static volatile double etaSeconds = -1, remainingM = -1;
    static volatile long ringAt, lastFixAt;
    static volatile int leadMin;

    private HandlerThread thread;
    private LocationManager locations;
    private PowerManager.WakeLock wakeLock;
    private Eta eta;
    private JSONArray after, notify;
    private String notifyText = "";
    private long tripId;
    private double destLat, destLng;
    private String style = "alarm", mapsKey = "", route = "", shownText = "";
    private boolean pro, warnedOffRoute, warnedPassed;
    private long lastGpsAt, googleAskedAt, googleArrivalAt, rangAt, arrivedAt;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("busbell", MODE_PRIVATE);
    }

    static boolean testBuild(Context c) {
        return (c.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    }

    /** Bought through Google Play, or switched on for testing in a test build. */
    static boolean isPro(Context c) {
        SharedPreferences p = prefs(c);
        return p.getBoolean("paid", false) || (testBuild(c) && p.getBoolean("testPro", false));
    }

    static Intent startIntent(Context c, String tripJson) {
        return new Intent(c, TrackerService.class).putExtra("trip", tripJson);
    }

    static synchronized void cancelTrip(Context c) {
        running = false; // a fix still being worked on must not set an alarm again
        AlarmManager alarms = c.getSystemService(AlarmManager.class);
        for (int id : new int[] { ALARM_TRIP, ALARM_SNOOZE, ALARM_WARNING }) alarms.cancel(ringIntent(c, id, new Bundle()));
        RingService.snoozedUntil = 0;
        c.stopService(new Intent(c, TrackerService.class));
    }

    /** What the ring says and does. kind: arrive, missed, wrong, nofix or test. */
    static Bundle ring(String name, String style, String kind, String text, String share) {
        Bundle b = new Bundle();
        b.putString("name", name);
        b.putString("style", style);
        b.putString("kind", kind);
        b.putString("text", text);
        b.putString("share", share);
        b.putInt("rerings", 2);
        return b;
    }

    static void scheduleRing(Context c, int id, long when, Bundle ring) {
        PendingIntent show = PendingIntent.getActivity(c, 2, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        c.getSystemService(AlarmManager.class).setAlarmClock(new AlarmManager.AlarmClockInfo(when, show), ringIntent(c, id, ring));
    }

    private static PendingIntent ringIntent(Context c, int id, Bundle ring) {
        Intent i = new Intent(c, RingService.class).putExtras(ring);
        return PendingIntent.getForegroundService(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Only while the trip is still on, so a cancel in the middle of a fix wins. */
    private static synchronized boolean ringIfRunning(Context c, int id, long when, Bundle ring) {
        if (!running) return false;
        scheduleRing(c, id, when, ring);
        return true;
    }

    static String arrivalText(int mins) {
        if (mins <= 1) return "Get down now. Your stop is right here.";
        return "Get ready. Your stop is about " + mins + " minutes away.";
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_CANCEL.equals(intent.getAction())) {
            cancelTrip(this);
            return START_NOT_STICKY;
        }
        stopUpdates(); // in case a trip was already running
        JSONObject trip;
        try {
            trip = new JSONObject(intent.getStringExtra("trip"));
        } catch (Exception e) {
            stopSelf();
            return START_NOT_STICKY;
        }

        pro = isPro(this);
        destName = trip.optString("name", "Your stop");
        route = trip.optString("title", "");
        destLat = trip.optDouble("lat", 0);
        destLng = trip.optDouble("lng", 0);
        leadMin = trip.optInt("lead", 10);
        style = trip.optString("style", "alarm");
        mapsKey = pro ? trip.optString("mapsKey", "").trim() : "";
        after = trip.optJSONArray("after");
        if (after == null) after = new JSONArray();
        notify = trip.optJSONArray("notify");
        notifyText = trip.optString("notifyText", "");
        tripId = System.currentTimeMillis();
        JSONArray flat = trip.optJSONArray("path");
        double[] path = new double[flat == null ? 0 : flat.length()];
        for (int i = 0; i < path.length; i++) path[i] = flat.optDouble(i);
        double destAlong = trip.optDouble("destAlong", path.length >= 3 ? path[path.length - 1] : 0);
        eta = new Eta(destLat, destLng, path, destAlong);

        etaSeconds = remainingM = -1;
        lastFixAt = lastGpsAt = googleAskedAt = googleArrivalAt = rangAt = arrivedAt = 0;
        offRoute = watching = arrivalRang = warnedOffRoute = warnedPassed = false;
        problem = shownText = "";
        RingService.snoozedUntil = 0;
        running = true;

        NotificationChannel ch = new NotificationChannel(CHANNEL, "Trip in progress", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
        startForeground(NOTIFICATION_ID, notification("Finding your location", "Cancel trip"), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);

        // If no location ever arrives, wake the person anyway rather than staying silent.
        ringAt = 0;
        getSystemService(AlarmManager.class).cancel(ringIntent(this, ALARM_SNOOZE, new Bundle()));
        scheduleRing(this, ALARM_TRIP, System.currentTimeMillis() + NO_FIX_LIMIT_MS,
            ring(destName, style, "nofix", "Your location could not be found. Check where you are.", ""));

        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "busbell:trip");
        wakeLock.acquire(6 * 60 * MINUTE);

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
        if (!running) return;
        long now = System.currentTimeMillis();
        boolean gps = LocationManager.GPS_PROVIDER.equals(fix.getProvider());
        if (fix.getAccuracy() > (gps ? 150 : 400)) return;
        if (SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos() > 60_000_000_000L) return;
        if (gps) lastGpsAt = now;
        else if (now - lastGpsAt < 30_000) return; // GPS is working, ignore rough cell-tower fixes

        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        eta.update(SystemClock.elapsedRealtime() / 1000.0, fix.getLatitude(), fix.getLongitude(), hour);
        lastFixAt = now;
        remainingM = eta.remainingM;
        offRoute = eta.offRoute;

        if (arrivalRang && rangAt == 0) rangAt = now; // the alarm went off on its own, e.g. after a GPS gap
        if (rangAt == 0) beforeRing(fix, now);
        else watchForMissedStop(now);
    }

    private void beforeRing(Location fix, long now) {
        double seconds = eta.seconds;
        if (!mapsKey.isEmpty()) {
            if (now - googleAskedAt > GOOGLE_EVERY_MS) {
                googleAskedAt = now;
                askGoogle(fix.getLatitude(), fix.getLongitude());
                now = System.currentTimeMillis();
            }
            if (googleArrivalAt > 0) seconds = Math.max(0, (googleArrivalAt - now) / 1000.0);
        }
        etaSeconds = seconds;

        if (pro && eta.leftRoute && !warnedOffRoute) {
            warnedOffRoute = true;
            String bus = route.isEmpty() ? "This bus" : "Bus " + route;
            ringIfRunning(this, ALARM_WARNING, now + 1000, ring(destName, style, "wrong",
                bus + " seems to have left its usual route. Check the board, or get down and change buses.", ""));
        }

        double wait = seconds - leadMin * 60;
        boolean ringNow = wait <= 0 || eta.arrived;
        int mins = ringNow ? (int) Math.round(seconds / 60) : leadMin;
        long when = ringNow ? now : now + (long) (wait * 1000);
        String share = "On the bus. About " + Math.max(1, mins) + " min from " + destName + ".";
        Bundle r = ring(destName, style, "arrive", arrivalText(mins), share);
        if (pro && notify != null && notify.length() > 0) {
            // Pro: tell the chosen contacts when this ring goes off.
            r.putString("notify", notify.toString());
            r.putString("notifyText", notifyText.isEmpty() ? share : notifyText.replace("{min}", String.valueOf(Math.max(1, mins))));
            r.putLong("tripId", tripId);
        }
        if (!ringIfRunning(this, ALARM_TRIP, when, r)) return;
        ringAt = when;

        if (ringNow) {
            rangAt = now;
            if (!pro || eta.passed) {
                finishTrip();
                return;
            }
            watching = true;
            showText("Rang. Watching in case you miss your stop.", "I got down");
            return;
        }
        showText("About " + Math.max(1, Math.round(seconds / 60)) + " min away. Rings around "
            + DateFormat.getTimeFormat(this).format(new Date(ringAt)), "Cancel trip");
    }

    /** Pro: after the ring, keep looking for a little while in case the stop goes by. */
    private void watchForMissedStop(long now) {
        if (!pro) {
            finishTrip();
            return;
        }
        watching = true;
        etaSeconds = eta.seconds;
        if (eta.arrived && arrivedAt == 0) arrivedAt = now;
        if (eta.passed && eta.onBusRoute()) {
            ringIfRunning(this, ALARM_WARNING, now + 1000, ring(destName, style, "missed", missedText(),
                "Missed my stop " + destName + ", getting down at the next one."));
            finishTrip();
            return;
        }
        if (eta.passed && !warnedPassed) {
            // A map place: the road may simply loop away and back, so ask rather than tell, and keep watching.
            warnedPassed = true;
            ringIfRunning(this, ALARM_WARNING, now + 1000, ring(destName, style, "missed",
                "You seem to be moving away from " + destName + ". Check whether you have passed it.",
                "I may have missed my stop " + destName + "."));
        }
        if ((arrivedAt > 0 && now - arrivedAt > WATCH_AFTER_ARRIVING_MS) || now - rangAt > WATCH_LONGEST_MS) {
            finishTrip();
            return;
        }
        showText("Rang. Watching in case you miss your stop.", "I got down");
    }

    private String missedText() {
        String text = "You have gone past " + destName + ".";
        for (int i = 0; i < after.length(); i++) {
            JSONArray stop = after.optJSONArray(i);
            if (stop == null || stop.optDouble(1) <= eta.along + 30) continue;
            long m = Math.round((stop.optDouble(1) - eta.along) / 50) * 50;
            return text + " Get down at " + stop.optString(0) + ", about " + Math.max(50, m) + " metres ahead.";
        }
        return text + " Get down at the next stop.";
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

    private void showText(String text, String button) {
        if (text.equals(shownText)) return;
        shownText = text;
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification(text, button));
    }

    private Notification notification(String text, String button) {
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
            .addAction(new Notification.Action.Builder(null, button, cancel).build())
            .build();
    }

    /** Stops following location. Any alarm already set still rings. */
    private void finishTrip() {
        running = false;
        watching = false;
        stopUpdates();
        stopSelf();
    }

    private void stopUpdates() {
        if (locations != null) locations.removeUpdates(this);
        if (thread != null) thread.quitSafely();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        thread = null;
    }

    @Override
    public void onDestroy() {
        stopUpdates();
        running = false;
        watching = false;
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
