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
    private static RingActivity open;

    private TextToSpeech voice;
    private boolean answered;

    static void ringingStopped() {
        if (open != null && !open.answered) open.finish();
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
        answered = false;
        show(intent);
    }

    private void show(Intent intent) {
        if (!RingService.ringing) { // opened from an old notification
            finish();
            return;
        }
        String name = intent.getStringExtra("name");
        String message = RingService.message(intent.getIntExtra("mins", 0));
        boolean call = "call".equals(intent.getStringExtra("style"));

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER);
        page.setBackgroundColor(Color.rgb(20, 24, 31));
        page.setPadding(dp(24), dp(48), dp(24), dp(48));

        if (call) page.addView(text("Bus Bell is calling", 18, Color.rgb(172, 182, 196)));
        page.addView(text(name, 36, Color.rgb(255, 178, 36)));
        TextView info = text(message, 22, Color.WHITE);
        page.addView(info);

        Button main = button(call ? "Answer" : "I'm awake, stop", Color.rgb(255, 178, 36), Color.rgb(20, 24, 31));
        page.addView(main);
        if (call) {
            Button decline = button("Decline", Color.rgb(52, 60, 74), Color.WHITE);
            page.addView(decline);
            decline.setOnClickListener(v -> stopRinging());
            main.setOnClickListener(v -> {
                if (answered) {
                    finish();
                    return;
                }
                answered = true;
                stopRinging();
                page.removeView(decline);
                main.setText("Hang up");
                speak(name + ". " + message);
            });
        } else {
            main.setOnClickListener(v -> stopRinging());
        }
        setContentView(page);
    }

    private void stopRinging() {
        stopService(new Intent(this, RingService.class));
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
