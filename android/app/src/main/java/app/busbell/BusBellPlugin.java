package app.busbell;

import android.Manifest;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import org.json.JSONException;

/** The bridge between the Angular screen and the Android services. */
@CapacitorPlugin(
    name = "BusBell",
    permissions = {
        @Permission(alias = "location", strings = { Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION }),
        @Permission(alias = "notifications", strings = { "android.permission.POST_NOTIFICATIONS" })
    }
)
public class BusBellPlugin extends Plugin {

    @PluginMethod
    public void start(PluginCall call) {
        boolean askNotifications = Build.VERSION.SDK_INT >= 33 && !has("android.permission.POST_NOTIFICATIONS");
        if (has(Manifest.permission.ACCESS_FINE_LOCATION) && !askNotifications) {
            startTrip(call);
        } else if (Build.VERSION.SDK_INT >= 33) {
            requestPermissionForAliases(new String[] { "location", "notifications" }, call, "permissionsAnswered");
        } else {
            requestPermissionForAlias("location", call, "permissionsAnswered");
        }
    }

    @PermissionCallback
    private void permissionsAnswered(PluginCall call) {
        startTrip(call);
    }

    private void startTrip(PluginCall call) {
        Context c = getContext();
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            call.reject("Bus Bell needs precise location to know when you are close. Allow it in the phone checks below.");
            return;
        }
        if (!c.getSystemService(LocationManager.class).isLocationEnabled()) {
            call.reject("Location is switched off on this phone. Turn it on and start again.");
            return;
        }
        double[] path;
        try {
            JSArray flat = call.getArray("path", new JSArray());
            path = new double[flat.length()];
            for (int i = 0; i < path.length; i++) path[i] = flat.getDouble(i);
        } catch (JSONException e) {
            call.reject("The route could not be read");
            return;
        }
        c.startForegroundService(new Intent(c, TrackerService.class)
            .putExtra("name", call.getString("name", "Your stop"))
            .putExtra("lat", call.getDouble("lat", 0.0).doubleValue())
            .putExtra("lng", call.getDouble("lng", 0.0).doubleValue())
            .putExtra("lead", call.getInt("lead", 10).intValue())
            .putExtra("style", call.getString("style", "alarm"))
            .putExtra("mapsKey", call.getString("mapsKey", ""))
            .putExtra("path", path));
        call.resolve();
    }

    @PluginMethod
    public void cancel(PluginCall call) {
        TrackerService.cancelTrip(getContext());
        call.resolve();
    }

    @PluginMethod
    public void stopRinging(PluginCall call) {
        getContext().stopService(new Intent(getContext(), RingService.class));
        call.resolve();
    }

    /** Rings in 5 seconds through the same alarm a real trip uses, so the screen can be locked first. */
    @PluginMethod
    public void testRing(PluginCall call) {
        TrackerService.scheduleRing(getContext(), System.currentTimeMillis() + 5000, "Test ring", call.getString("style", "alarm"), 10);
        call.resolve();
    }

    @PluginMethod
    public void status(PluginCall call) {
        JSObject o = new JSObject();
        o.put("ringing", RingService.ringing);
        o.put("running", TrackerService.running);
        o.put("name", TrackerService.destName);
        o.put("etaSeconds", TrackerService.etaSeconds);
        o.put("remainingM", TrackerService.remainingM);
        o.put("ringAt", TrackerService.ringAt);
        o.put("lastFixAt", TrackerService.lastFixAt);
        o.put("lead", TrackerService.leadMin);
        o.put("offRoute", TrackerService.offRoute);
        o.put("problem", TrackerService.problem);
        call.resolve(o);
    }

    @PluginMethod
    public void checks(PluginCall call) {
        Context c = getContext();
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        JSObject o = new JSObject();
        o.put("location", has(Manifest.permission.ACCESS_FINE_LOCATION));
        o.put("notifications", nm.areNotificationsEnabled());
        o.put("battery", c.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(c.getPackageName()));
        o.put("fullScreen", Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent());
        call.resolve(o);
    }

    /** Opens the Android settings page that fixes one of the checks above. */
    @PluginMethod
    public void fix(PluginCall call) {
        Uri app = Uri.parse("package:" + getContext().getPackageName());
        Intent i;
        switch (call.getString("what", "")) {
            case "battery":
                i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app);
                break;
            case "fullScreen":
                i = new Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT", app);
                break;
            case "notifications":
                i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getContext().getPackageName());
                break;
            default:
                i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app);
        }
        getActivity().startActivity(i);
        call.resolve();
    }

    private boolean has(String permission) {
        return getContext().checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }
}
