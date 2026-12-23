package app.busbell;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.telephony.SmsManager;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Messages to trusted contacts.
 *
 * Google Play only lets default SMS apps declare the SEND_SMS permission, so it is declared in the test
 * build alone (src/debug/AndroidManifest.xml). There, SMS can go out automatically. In the Play build,
 * the phone's SMS app opens with everything filled in and you press send. WhatsApp always needs a tap.
 */
final class Messages {
    private Messages() {}

    /** True only in a build whose manifest asks for SEND_SMS, i.e. the test APK. */
    static boolean smsPossible(Context c) {
        try {
            PackageInfo info = c.getPackageManager().getPackageInfo(c.getPackageName(), PackageManager.GET_PERMISSIONS);
            if (info.requestedPermissions == null) return false;
            for (String p : info.requestedPermissions) if (Manifest.permission.SEND_SMS.equals(p)) return true;
        } catch (PackageManager.NameNotFoundException ignored) {
            // cannot happen for our own package
        }
        return false;
    }

    static boolean canAutoSms(Context c) {
        return smsPossible(c) && c.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    /** "98450 12345" becomes "+919845012345". Numbers with a country code are kept. */
    static String phone(String raw) {
        String digits = raw.replaceAll("[^0-9]", "");
        if (raw.trim().startsWith("+")) return "+" + digits;
        if (digits.length() == 10) return "+91" + digits;
        if (digits.length() == 11 && digits.startsWith("0")) return "+91" + digits.substring(1);
        return "+" + digits;
    }

    static List<String> phones(JSONArray contacts) {
        List<String> list = new ArrayList<>();
        for (int i = 0; contacts != null && i < contacts.length(); i++) {
            JSONObject c = contacts.optJSONObject(i);
            if (c != null && !c.optString("phone").isEmpty()) list.add(phone(c.optString("phone")));
        }
        return list;
    }

    static String names(JSONArray contacts) {
        List<String> list = new ArrayList<>();
        for (int i = 0; contacts != null && i < contacts.length(); i++) {
            JSONObject c = contacts.optJSONObject(i);
            if (c != null) list.add(c.optString("name", c.optString("phone")));
        }
        return String.join(", ", list);
    }

    /** Sends straight away. Only call when canAutoSms is true. */
    static void sendSms(Context c, List<String> phones, String text) {
        SmsManager sms = Build.VERSION.SDK_INT >= 31 ? c.getSystemService(SmsManager.class) : SmsManager.getDefault();
        for (String p : phones) sms.sendMultipartTextMessage(p, null, sms.divideMessage(text), null, null);
    }

    /** The phone's SMS app, with every number and the message filled in. */
    static Intent smsApp(List<String> phones, String text) {
        return new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(String.join(",", phones), ",+")))
            .putExtra("sms_body", text)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /** One person: their WhatsApp chat. Several: WhatsApp's own list, where you tick the chats. */
    static Intent whatsApp(Context c, List<String> phones, String text) {
        if (phones.size() == 1) {
            String digits = phones.get(0).replaceAll("[^0-9]", "");
            return new Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + digits + "?text=" + Uri.encode(text)))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
        for (String pkg : new String[] { "com.whatsapp", "com.whatsapp.w4b" }) {
            if (new Intent(send).setPackage(pkg).resolveActivity(c.getPackageManager()) != null) {
                return send.setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
        }
        return Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
