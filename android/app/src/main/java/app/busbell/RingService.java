package app.busbell;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.VibrationEffect;
import java.util.List;
import org.json.JSONArray;
import android.os.Vibrator;

/** Started by a system alarm. Rings and vibrates until the person says they're awake, or snoozes (Pro). */
public class RingService extends Service {
    static final String ACTION_AWAKE = "awake";
    static final String ACTION_SNOOZE = "snooze";
    private static final String CHANNEL = "ring";
    private static final long SNOOZE_MS = 2 * 60 * 1000;

    static volatile boolean ringing;
    static volatile long snoozedUntil;
    static volatile Bundle current = new Bundle();
    private static long notifiedTrip; // send once per trip, not again on the second ring

    private MediaPlayer player;

    /** Pro: the arrival and missed-stop rings come back twice if not answered with "I'm awake". */
    static boolean canSnooze(Context c, Bundle ring) {
        String kind = ring.getString("kind", "");
        return TrackerService.isPro(c) && ring.getInt("rerings", 0) > 0 && (kind.equals("arrive") || kind.equals("missed"));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_AWAKE : intent.getAction();
        if (ACTION_AWAKE.equals(action) || ACTION_SNOOZE.equals(action)) {
            if (ACTION_SNOOZE.equals(action) && ringing && canSnooze(this, current)) {
                Bundle again = new Bundle(current);
                again.putInt("rerings", current.getInt("rerings") - 1);
                snoozedUntil = System.currentTimeMillis() + SNOOZE_MS;
                TrackerService.scheduleRing(this, TrackerService.ALARM_SNOOZE, snoozedUntil, again);
            }
            stopSelf();
            return START_NOT_STICKY;
        }

        Bundle ring = intent.getExtras() == null ? new Bundle() : intent.getExtras();
        current = ring;
        ringing = true;
        snoozedUntil = 0;
        String kind = ring.getString("kind", "");
        String style = ring.getString("style", "alarm");
        if (kind.equals("nofix") || (kind.equals("arrive") && !TrackerService.isPro(this))) {
            stopService(new Intent(this, TrackerService.class));
        } else if (kind.equals("arrive")) {
            TrackerService.arrivalRang = true; // Pro keeps watching in case the stop is missed
        }

        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Get-down alarm", NotificationManager.IMPORTANCE_HIGH);
        ch.setSound(null, null); // the sound is played below so that it loops
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);

        Intent screen = new Intent(this, RingActivity.class)
            .putExtras(ring)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent open = PendingIntent.getActivity(
            this, 5, screen, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder n = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle(ring.getString("name", "Bus Bell"))
            .setContentText(ring.getString("text", ""))
            .setStyle(new Notification.BigTextStyle().bigText(ring.getString("text", "")))
            .setCategory("call".equals(style) ? Notification.CATEGORY_CALL : Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .addAction(new Notification.Action.Builder(null, "I'm awake", action(ACTION_AWAKE, 6)).build());
        if (canSnooze(this, ring)) {
            n.addAction(new Notification.Action.Builder(null, "Snooze 2 min", action(ACTION_SNOOZE, 7)).build());
        }
        startForeground(7, n.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);

        play("call".equals(style) ? RingtoneManager.TYPE_RINGTONE : RingtoneManager.TYPE_ALARM);
        if (kind.equals("arrive")) notifyContacts(ring);
        return START_NOT_STICKY;
    }

    /** Pro auto-message. Test build with SMS allowed: sends. Otherwise: a notification, one tap to send. */
    private void notifyContacts(Bundle ring) {
        long trip = ring.getLong("tripId", 0);
        String json = ring.getString("notify", "");
        if (trip == 0 || trip == notifiedTrip || json.isEmpty() || !TrackerService.isPro(this)) return;
        notifiedTrip = trip;
        JSONArray contacts;
        try {
            contacts = new JSONArray(json);
        } catch (Exception e) {
            return;
        }
        List<String> phones = Messages.phones(contacts);
        if (phones.isEmpty()) return;
        String text = ring.getString("notifyText", "");
        String names = Messages.names(contacts);

        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("messages", "Messages to contacts", NotificationManager.IMPORTANCE_DEFAULT));
        Notification.Builder n = new Notification.Builder(this, "messages").setSmallIcon(R.drawable.ic_bell).setAutoCancel(true);
        if (Messages.canAutoSms(this)) {
            try {
                Messages.sendSms(this, phones, text);
                nm.notify(30, n.setContentTitle("SMS sent to " + names).setContentText(text).build());
                return;
            } catch (Exception e) {
                // no SIM, no signal or blocked: offer the manual way below
            }
        }
        PendingIntent sms = PendingIntent.getActivity(this, 20, Messages.smsApp(phones, text),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent whatsApp = PendingIntent.getActivity(this, 21, Messages.whatsApp(this, phones, text),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm.notify(30, n.setContentTitle("Tell " + names)
            .setContentText(text)
            .setContentIntent(sms)
            .addAction(new Notification.Action.Builder(null, "Send SMS", sms).build())
            .addAction(new Notification.Action.Builder(null, "WhatsApp", whatsApp).build())
            .build());
    }

    private PendingIntent action(String name, int id) {
        return PendingIntent.getService(this, id, new Intent(this, RingService.class).setAction(name), PendingIntent.FLAG_IMMUTABLE);
    }

    private void play(int type) {
        stopSound();
        AudioManager audio = getSystemService(AudioManager.class);
        try {
            // A muted alarm is a missed stop, so bring it up to at least half.
            int half = (audio.getStreamMaxVolume(AudioManager.STREAM_ALARM) + 1) / 2;
            if (audio.getStreamVolume(AudioManager.STREAM_ALARM) < half) {
                audio.setStreamVolume(AudioManager.STREAM_ALARM, half, 0);
            }
        } catch (SecurityException ignored) {
            // Some Do Not Disturb modes block volume changes; still ring at the current level.
        }
        Uri own = Uri.parse("android.resource://" + getPackageName() + "/" + R.raw.bell);
        if (!playUri(RingtoneManager.getDefaultUri(type))) playUri(own);

        getSystemService(Vibrator.class).vibrate(
            VibrationEffect.createWaveform(new long[] { 0, 700, 400 }, 0),
            new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
    }

    private boolean playUri(Uri uri) {
        if (uri == null) return false;
        MediaPlayer p = new MediaPlayer();
        try {
            p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
            p.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            p.setDataSource(this, uri);
            p.setLooping(true);
            p.prepare();
            p.start();
            player = p;
            return true;
        } catch (Exception e) {
            p.release();
            return false;
        }
    }

    private void stopSound() {
        if (player != null) player.release();
        player = null;
        getSystemService(Vibrator.class).cancel();
    }

    @Override
    public void onDestroy() {
        ringing = false;
        stopSound();
        RingActivity.ringingStopped();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
