package app.busbell;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;

/** Opened by a Home or Office shortcut: starts that saved trip without showing the app. */
public class StartTripActivity extends Activity {
    private boolean done;

    @Override
    protected void onResume() {
        super.onResume(); // the app is in front now, which Android requires to start location tracking
        if (done) return;
        done = true;
        try {
            SharedPreferences p = TrackerService.prefs(this);
            int index = getIntent().getIntExtra("saved", -1);
            JSONObject trip = new JSONArray(p.getString("saved", "[]")).getJSONObject(index).getJSONObject("trip");
            boolean located = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            if (!TrackerService.isPro(this) || !located) throw new Exception("open the app instead");
            trip.put("lead", p.getInt("lead", 10));
            trip.put("style", p.getString("style", "alarm"));
            trip.put("mapsKey", p.getString("mapsKey", ""));
            startForegroundService(TrackerService.startIntent(this, trip.toString()));
            Toast.makeText(this, "Bus Bell will wake you before " + trip.optString("name"), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        finish();
    }
}
