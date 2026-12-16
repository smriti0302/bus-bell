package app.busbell;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

/** Started by the system alarm. Rings and vibrates until the person stops it. */
public class RingService extends Service {
    static final String ACTION_STOP = "stop";
    private static final String CHANNEL = "ring";
    static volatile boolean ringing;

    private MediaPlayer player;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String name = intent.getStringExtra("name");
        String style = intent.getStringExtra("style");
        int mins = intent.getIntExtra("mins", 0);
        ringing = true;

        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Get-down alarm", NotificationManager.IMPORTANCE_HIGH);
        ch.setSound(null, null); // the sound is played below so that it loops
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);

        Intent screen = new Intent(this, RingActivity.class)
            .putExtras(intent)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent open = PendingIntent.getActivity(
            this, 5, screen, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(
            this, 6, new Intent(this, RingService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle(name)
            .setContentText(message(mins))
            .setCategory("call".equals(style) ? Notification.CATEGORY_CALL : Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .addAction(new Notification.Action.Builder(null, "Stop ringing", stop).build())
            .build();
        startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);

        stopService(new Intent(this, TrackerService.class));
        play("call".equals(style) ? RingtoneManager.TYPE_RINGTONE : RingtoneManager.TYPE_ALARM);
        return START_NOT_STICKY;
    }

    static String message(int mins) {
        if (mins < 0) return "Your location could not be found. Check where you are.";
        if (mins <= 1) return "Get down now. Your stop is right here.";
        return "Get ready. Your stop is about " + mins + " minutes away.";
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
