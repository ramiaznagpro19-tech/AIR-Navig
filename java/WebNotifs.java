package app.airnavig;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import androidx.annotation.NonNull;
import java.util.HashMap;
import java.util.Map;
import org.mozilla.geckoview.WebNotification;
import org.mozilla.geckoview.WebNotificationDelegate;

/**
 * Notifications des sites (seulement ceux que tu as autorisés) affichées comme de vraies notifications Android.
 * Un appui ouvre AIR Navig et prévient le site (comme dans Firefox).
 */
final class WebNotifs implements WebNotificationDelegate {
    static final String CHANNEL = "sites";
    static final String EXTRA = "air_notif";
    private static final Map<String, WebNotification> live = new HashMap<>();
    private static final Map<String, Integer> ids = new HashMap<>();
    // Jeton secret par notification : une autre appli ne peut pas simuler un appui (et offrir au site un « clic »).
    private static final Map<String, String> tokens = new HashMap<>();
    private static int seq = 1000;
    private final Context app;

    WebNotifs(Context c) {
        app = c.getApplicationContext();
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Notifications des sites", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("Messages envoyés par les sites que tu as autorisés");
            nm.createNotificationChannel(ch);
        }
    }

    private static String key(WebNotification n) {
        return (n.origin == null ? "" : n.origin) + "|" + (n.tag == null || n.tag.isEmpty() ? String.valueOf(System.identityHashCode(n)) : n.tag);
    }

    @Override
    public void onShowNotification(@NonNull WebNotification n) {
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        if (nm == null) return;
        String k = key(n);
        Integer id = ids.get(k);
        if (id == null) {
            id = seq++;
            ids.put(k, id);
        }
        live.put(k, n);
        String tok = java.util.UUID.randomUUID().toString();
        tokens.values().remove(k);
        tokens.put(tok, k);
        Intent open = new Intent(app, MainActivity.class).putExtra(EXTRA, tok).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(app, id, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String host = n.origin == null ? null : Uri.parse(n.origin).getHost();
        Notification.Builder b = new Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(n.title == null || n.title.isEmpty() ? host : n.title)
                .setContentText(n.text)
                .setStyle(new Notification.BigTextStyle().bigText(n.text))
                .setSubText(host)
                .setAutoCancel(!n.requireInteraction)
                .setContentIntent(pi);
        if (n.silent) b.setOnlyAlertOnce(true);
        try {
            nm.notify(id, b.build());
        } catch (SecurityException e) {
            // Notifications refusées dans les réglages Android.
        }
    }

    @Override
    public void onCloseNotification(@NonNull WebNotification n) {
        String k = key(n);
        Integer id = ids.remove(k);
        live.remove(k);
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        if (nm != null && id != null) nm.cancel(id);
    }

    /** Appui sur une notification : le site est prévenu. */
    static void clicked(String tok) {
        String k = tokens.remove(tok);
        if (k == null) return;
        WebNotification n = live.remove(k);
        ids.remove(k);
        if (n != null) {
            try {
                n.click();
            } catch (Throwable ignored) {
            }
        }
    }
}
