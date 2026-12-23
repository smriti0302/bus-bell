package app.busbell;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The full screen shown over the lock screen while ringing. */
public class RingActivity extends Activity {
    // "Sunset ride" palette
    private static final int INK = Color.rgb(43, 25, 61), AMBER = Color.rgb(249, 237, 105), GREY = Color.rgb(106, 44, 112);
    private static RingActivity open;

    private TextToSpeech voice;
    private boolean handled; // the person pressed something; keep the screen when ringing stops

    static void ringingStopped() {
        if (open != null && !open.handled) open.finish();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        open = this;
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        show(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handled = false;
        show(intent);
    }

    private void show(Intent intent) {
        if (!RingService.ringing) { // opened from an old notification
            finish();
            return;
        }
        Bundle ring = intent.getExtras() == null ? new Bundle() : intent.getExtras();
        boolean call = "call".equals(ring.getString("style"));
        boolean snooze = RingService.canSnooze(this, ring);

        LinearLayout page = page(ring, call ? "Bus Bell is calling" : null);
        Button main = button(call ? "Answer" : "I'm awake", AMBER, INK);
        page.addView(main);
        main.setOnClickListener(v -> awake(ring, call));
        if (call || snooze) {
            Button second = button(snooze ? "Snooze 2 min" : "Decline", GREY, Color.WHITE);
            page.addView(second);
            second.setOnClickListener(v -> {
                handled = false;
                stop(snooze ? RingService.ACTION_SNOOZE : RingService.ACTION_AWAKE);
            });
        }
        setContentView(page);
    }

    /** Ringing stops. A call speaks the message; Pro offers to tell family. */
    private void awake(Bundle ring, boolean call) {
        String share = ring.getString("share", "");
        boolean family = TrackerService.isPro(this) && !share.isEmpty();
        handled = call || family;
        stop(RingService.ACTION_AWAKE);
        if (!handled) return;

        LinearLayout page = page(ring, null);
        if (call) speak(ring.getString("name") + ". " + ring.getString("text"));
        if (family) {
            Button tell = button("Message contacts", AMBER, INK);
            tell.setOnClickListener(v -> {
                BusBellPlugin.pendingMessage = share; // the app opens its contact list with this message
                startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                finish();
            });
            page.addView(tell);
        }
        Button done = button(call ? "Hang up" : "Done", GREY, Color.WHITE);
        done.setOnClickListener(v -> finish());
        page.addView(done);
        setContentView(page);
    }

    private void stop(String action) {
        startService(new Intent(this, RingService.class).setAction(action));
    }

    private LinearLayout page(Bundle ring, String heading) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER);
        page.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] { INK, GREY }));
        page.setPadding(dp(24), dp(48), dp(24), dp(48));
        if (heading != null) page.addView(text(heading, 18, Color.rgb(234, 217, 236)));
        page.addView(text(ring.getString("name", ""), 36, AMBER));
        page.addView(text(ring.getString("text", ""), 22, Color.WHITE));
        return page;
    }

    private void speak(String words) {
        voice = new TextToSpeech(this, status -> {
            if (status != TextToSpeech.SUCCESS) return;
            voice.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
            voice.speak(words, TextToSpeech.QUEUE_FLUSH, null, "1");
            voice.speak(words, TextToSpeech.QUEUE_ADD, null, "2");
        });
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, 0, 0, dp(20));
        return t;
    }

    private Button button(String s, int background, int color) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(22);
        b.setTextColor(color);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(background);
        shape.setCornerRadius(dp(16));
        b.setBackground(shape);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(76));
        p.topMargin = dp(16);
        b.setLayoutParams(p);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        if (voice != null) voice.shutdown();
        if (open == this) open = null;
        super.onDestroy();
    }
}
