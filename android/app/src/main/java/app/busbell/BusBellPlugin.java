package app.busbell;

import android.Manifest;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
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
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** The bridge between the Angular screen and the Android services. */
@CapacitorPlugin(
    name = "BusBell",
    permissions = {
        @Permission(alias = "location", strings = { Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION }),
        @Permission(alias = "notifications", strings = { "android.permission.POST_NOTIFICATIONS" })
    }
)
public class BusBellPlugin extends Plugin {
    private Store store;

    @Override
    public void load() {
        store = new Store(getContext(), () -> notifyListeners("pro", proState()));
    }

    @Override
    protected void handleOnResume() {
        super.handleOnResume();
        if (store != null) store.refresh(() -> notifyListeners("pro", proState()));
    }

    // ---- Trips ----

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
        saveSettings(call.getData());
        c.startForegroundService(TrackerService.startIntent(c, call.getData().toString()));
        call.resolve();
    }

    @PluginMethod
    public void cancel(PluginCall call) {
        TrackerService.cancelTrip(getContext());
        call.resolve();
    }

    @PluginMethod
    public void stopRinging(PluginCall call) {
        getContext().startService(new Intent(getContext(), RingService.class).setAction(RingService.ACTION_AWAKE));
        call.resolve();
    }

    /** Rings in 5 seconds through the same alarm a real trip uses, so the screen can be locked first. */
    @PluginMethod
    public void testRing(PluginCall call) {
        TrackerService.scheduleRing(getContext(), TrackerService.ALARM_WARNING, System.currentTimeMillis() + 5000,
            TrackerService.ring("Test ring", call.getString("style", "alarm"), "test", TrackerService.arrivalText(10), ""));
        call.resolve();
    }

    @PluginMethod
    public void status(PluginCall call) {
        JSObject o = new JSObject();
        o.put("ringing", RingService.ringing);
        o.put("snoozedUntil", RingService.snoozedUntil);
        o.put("running", TrackerService.running);
        o.put("watching", TrackerService.watching);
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

    // ---- Phone checks ----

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

    // ---- Pro ----

    private JSObject proState() {
        JSObject o = new JSObject();
        o.put("pro", TrackerService.isPro(getContext()));
        o.put("price", store == null ? "" : store.price);
        o.put("storeReady", store != null && store.ready);
        o.put("testBuild", TrackerService.testBuild(getContext()));
        o.put("testPro", TrackerService.prefs(getContext()).getBoolean("testPro", false));
        return o;
    }

    @PluginMethod
    public void proStatus(PluginCall call) {
        call.resolve(proState());
    }

    @PluginMethod
    public void buy(PluginCall call) {
        String error = store.buy(getActivity());
        if (error != null) call.reject(error);
        else call.resolve();
    }

    @PluginMethod
    public void restore(PluginCall call) {
        if (!store.ready) {
            call.reject("Restoring works once Bus Bell is installed from Google Play.");
            return;
        }
        store.refresh(() -> {
            notifyListeners("pro", proState());
            call.resolve(proState());
        });
    }

    /** Test builds only: try Pro without paying. Ignored in the Play Store version. */
    @PluginMethod
    public void setTestPro(PluginCall call) {
        TrackerService.prefs(getContext()).edit().putBoolean("testPro", call.getBoolean("on", false)).apply();
        updateShortcuts();
        call.resolve(proState());
        notifyListeners("pro", proState());
    }

    // ---- Settings, saved trips, sharing ----

    @PluginMethod
    public void saveSettings(PluginCall call) {
        saveSettings(call.getData());
        call.resolve();
    }

    private void saveSettings(JSObject o) {
        SharedPreferences.Editor e = TrackerService.prefs(getContext()).edit();
        if (o.has("lead")) e.putInt("lead", o.optInt("lead", 10));
        if (o.has("style")) e.putString("style", o.optString("style", "alarm"));
        if (o.has("mapsKey")) e.putString("mapsKey", o.optString("mapsKey", ""));
        if (o.has("family")) e.putString("family", o.optString("family", ""));
        e.apply();
    }

    /** items: [{label, trip}]. Also shown when you long-press the app icon. */
    @PluginMethod
    public void saveTrips(PluginCall call) {
        JSArray items = call.getArray("items", new JSArray());
        TrackerService.prefs(getContext()).edit().putString("saved", items.toString()).apply();
        updateShortcuts();
        call.resolve();
    }

    /** Puts one saved trip on the home screen as its own icon. */
    @PluginMethod
    public void pinTrip(PluginCall call) {
        ShortcutManager sm = getContext().getSystemService(ShortcutManager.class);
        List<ShortcutInfo> all = shortcuts();
        int index = call.getInt("index", 0);
        if (!sm.isRequestPinShortcutSupported() || index >= all.size()) {
            call.reject("This phone's home screen does not accept shortcuts. Long-press the Bus Bell icon instead.");
            return;
        }
        sm.requestPinShortcut(all.get(index), null);
        call.resolve();
    }

    private List<ShortcutInfo> shortcuts() {
        Context c = getContext();
        List<ShortcutInfo> list = new ArrayList<>();
        try {
            JSONArray saved = new JSONArray(TrackerService.prefs(c).getString("saved", "[]"));
            for (int i = 0; i < saved.length() && i < 4; i++) {
                JSONObject item = saved.getJSONObject(i);
                Intent open = new Intent(c, StartTripActivity.class).setAction(Intent.ACTION_VIEW).putExtra("saved", i);
                list.add(new ShortcutInfo.Builder(c, "saved-" + i)
                    .setShortLabel(item.optString("label", "Trip"))
                    .setLongLabel(item.optString("label", "Trip") + ": " + item.getJSONObject("trip").optString("name"))
                    .setIcon(Icon.createWithResource(c, R.drawable.ic_shortcut))
                    .setIntent(open)
                    .build());
            }
        } catch (Exception ignored) {
            // A broken list just means no shortcuts.
        }
        return list;
    }

    private void updateShortcuts() {
        ShortcutManager sm = getContext().getSystemService(ShortcutManager.class);
        if (TrackerService.isPro(getContext())) sm.setDynamicShortcuts(shortcuts());
        else sm.removeAllDynamicShortcuts();
    }

    @PluginMethod
    public void share(PluginCall call) {
        shareText(getContext(), call.getString("text", ""));
        call.resolve();
    }

    /** Opens WhatsApp to the saved family number, or the phone's share sheet when there is none. */
    static void shareText(Context c, String text) {
        String digits = TrackerService.prefs(c).getString("family", "").replaceAll("[^0-9]", "");
        if (digits.length() == 10) digits = "91" + digits; // an Indian mobile number without +91
        Intent i;
        if (!digits.isEmpty()) {
            i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + digits + "?text=" + Uri.encode(text)));
        } else {
            i = Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null);
        }
        c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private boolean has(String permission) {
        return getContext().checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }
}
