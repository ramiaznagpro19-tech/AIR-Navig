package app.airnavig;

import android.Manifest;
import android.net.Uri;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSession.PermissionDelegate;

/**
 * Autorisations des sites.
 *
 * <p>Règle : aucun site — local ou non — n'a d'autorisation au départ. Quand un site en demande une,
 * AIR Navig te pose la question ; si tu acceptes, TOUT ce que le site a demandé lui est accordé
 * (caméra ET micro, position précise, notifications, cookies dans un cadre intégré, réseau local…).
 * Les sites locaux (localhost, 192.168.x.x, fichiers du téléphone) suivent la même règle : rien
 * d'automatique, une question à chaque nouvelle demande. Les décisions « toujours » sont gardées
 * (sauf en navigation privée). Les réglages globaux (Autorisations › Micro / Caméra / Position)
 * peuvent couper une catégorie entière.
 */
final class Perms implements PermissionDelegate {
    private final MainActivity act;

    Perms(MainActivity act) {
        this.act = act;
    }

    /** Origine affichée et mémorisée : « https://site:port », ou « fichiers du téléphone » pour file://. */
    static String origin(String uri) {
        // Fichiers locaux : une autorisation vaut pour CE fichier seulement (avant, « toujours » pour un fichier
        // valait pour tous les fichiers HTML du téléphone, y compris un fichier piégé téléchargé).
        if (uri != null && (uri.startsWith("file:") || uri.startsWith("content:"))) {
            String p = uri;
            int cut = p.indexOf('#');
            if (cut >= 0) p = p.substring(0, cut);
            cut = p.indexOf('?');
            if (cut >= 0) p = p.substring(0, cut);
            return p.startsWith("content:") ? p : "file://" + Uri.parse(p).getPath();
        }
        Uri u = Uri.parse(uri == null ? "" : uri);
        if (u.getScheme() == null || u.getHost() == null) return uri == null ? "" : uri;
        return u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
    }

    /** Site distant non chiffré (http:// hors réseau local). */
    static boolean insecureRemote(String origin) {
        return origin != null && origin.startsWith("http://") && !isLocal(origin);
    }

    static boolean isLocal(String origin) {
        return origin != null && (origin.startsWith("file:") || origin.startsWith("content:")
                || MainActivity.isPrivateHost(Uri.parse(origin).getHost()));
    }

    /** Texte « dans un cadre intégré de X » quand la demande vient d'une iframe d'un autre site. */
    private static String frame(ContentPermission p, String origin) {
        if (p.thirdPartyOrigin == null || p.thirdPartyOrigin.isEmpty()) return "";
        String o = origin(p.thirdPartyOrigin);
        if (o.equals(origin)) return "";
        String h = Uri.parse(o).getHost();
        return " (demandé par un cadre intégré : " + (h == null ? o : h) + ")";
    }

    /** Gecko a besoin d'une autorisation Android (caméra, micro, position). */
    @Override
    public void onAndroidPermissionsRequest(@NonNull GeckoSession session, @Nullable String[] permissions,
                                            @NonNull Callback callback) {
        if (permissions == null || permissions.length == 0) {
            callback.grant();
            return;
        }
        act.requestAndroid(permissions, callback);
    }

    @Nullable
    @Override
    public GeckoResult<Integer> onContentPermissionRequest(@NonNull GeckoSession session, @NonNull ContentPermission perm) {
        // La demande vient de la page affichée ; une iframe d'un autre site est signalée dans la question.
        final String origin = origin(perm.uri);
        final String fr = frame(perm, origin);
        switch (perm.permission) {
            case PERMISSION_GEOLOCATION:
                if (!act.allowGeo || insecureRemote(origin)) return deny(origin);
                return ask(origin, "geo", "ta position" + fr, null);
            case PERMISSION_DESKTOP_NOTIFICATION:
                return ask(origin, "notif", "t’envoyer des notifications" + fr, () -> act.requestNotifications());
            case PERMISSION_MEDIA_KEY_SYSTEM_ACCESS:
                return ask(origin, "drm", "lire des vidéos protégées (DRM)" + fr, null);
            case PERMISSION_PERSISTENT_STORAGE:
                return ask(origin, "store", "garder ses données sur le téléphone (stockage permanent)" + fr, null);
            case PERMISSION_STORAGE_ACCESS:
                return ask(origin, "cookies", "ses cookies dans un cadre intégré (connexion, lecteur vidéo, paiement…)" + fr, null);
            case PERMISSION_LOCAL_NETWORK_ACCESS:
                return ask(origin, "lna", "ton réseau local (box, appareils, serveurs en local)" + fr, null);
            case PERMISSION_LOCAL_DEVICE_ACCESS:
                return ask(origin, "lna", "les serveurs de ce téléphone (localhost)" + fr, null);
            case PERMISSION_XR:
                return ask(origin, "xr", "la réalité virtuelle / augmentée" + fr, null);
            case PERMISSION_AUTOPLAY_INAUDIBLE:
                return GeckoResult.fromValue(ContentPermission.VALUE_ALLOW);
            case PERMISSION_AUTOPLAY_AUDIBLE: {
                // Son automatique : accordé aux sites que tu as déjà autorisés « toujours » pour le micro, la caméra ou la lecture protégée.
                boolean trusted = Boolean.TRUE.equals(act.siteDecision(origin + "|mic"))
                        || Boolean.TRUE.equals(act.siteDecision(origin + "|cam"))
                        || Boolean.TRUE.equals(act.siteDecision(origin + "|drm"));
                return GeckoResult.fromValue(trusted ? ContentPermission.VALUE_ALLOW : ContentPermission.VALUE_DENY);
            }
            case PERMISSION_TRACKING:
                // Exception au blocage des traqueurs : jamais.
                return GeckoResult.fromValue(ContentPermission.VALUE_DENY);
            default:
                return ask(origin, "p" + perm.permission, "une autorisation spéciale" + fr, null);
        }
    }

    private GeckoResult<Integer> deny(String origin) {
        act.call("onPerm", origin + "|refusé");
        return GeckoResult.fromValue(ContentPermission.VALUE_DENY);
    }

    private GeckoResult<Integer> ask(final String origin, final String kind, final String what, @Nullable final Runnable onAllow) {
        Boolean d = act.siteDecision(origin + "|" + kind);
        if (d != null) {
            if (d) {
                if (onAllow != null) onAllow.run();
                act.call("onPerm", origin + "|" + what);
                return GeckoResult.fromValue(ContentPermission.VALUE_ALLOW);
            }
            return deny(origin);
        }
        final GeckoResult<Integer> res = new GeckoResult<>();
        act.askSite(origin, what, (allow, remember) -> {
            if (remember) act.rememberSite(origin + "|" + kind, allow);
            if (allow) {
                if (onAllow != null) onAllow.run();
                act.call("onPerm", origin + "|" + what);
                res.complete(ContentPermission.VALUE_ALLOW);
            } else {
                act.call("onPerm", origin + "|refusé");
                res.complete(ContentPermission.VALUE_DENY);
            }
        }, () -> res.complete(ContentPermission.VALUE_DENY));
        return res;
    }

    /** Caméra / micro (getUserMedia, enregistrement audio et vidéo). Accepter accorde tout ce que le site a demandé. */
    @Override
    public void onMediaPermissionRequest(@NonNull GeckoSession session, @NonNull String uri,
                                         @Nullable MediaSource[] video, @Nullable MediaSource[] audio,
                                         @NonNull MediaCallback callback) {
        final String origin = origin(uri);
        // Site distant en http:// (non chiffré) : n'importe qui sur le même Wi-Fi peut modifier la page,
        // donc jamais de caméra ni de micro. Les sites locaux (localhost, 192.168…, fichiers) restent possibles.
        if (insecureRemote(origin)) {
            act.call("onPerm", origin + "|refusé");
            callback.reject();
            return;
        }
        MediaSource cam = null;
        MediaSource mic = null;
        if (video != null && act.allowCam) {
            for (MediaSource s : video) {
                if (s.source == MediaSource.SOURCE_CAMERA) {
                    cam = s;
                    break;
                }
            }
        }
        if (audio != null && act.allowMic) {
            for (MediaSource s : audio) {
                if (s.source == MediaSource.SOURCE_MICROPHONE || s.source == MediaSource.SOURCE_AUDIOCAPTURE) {
                    mic = s;
                    break;
                }
            }
        }
        Boolean dc = cam == null ? null : act.siteDecision(origin + "|cam");
        Boolean dm = mic == null ? null : act.siteDecision(origin + "|mic");
        if (Boolean.FALSE.equals(dc)) cam = null;
        if (Boolean.FALSE.equals(dm)) mic = null;
        if (cam == null && mic == null) {
            act.call("onPerm", origin + "|refusé");
            callback.reject();
            return;
        }
        final List<String> undecided = new ArrayList<>();
        if (cam != null && dc == null) undecided.add("la caméra (photo, vidéo, appels)");
        if (mic != null && dm == null) undecided.add("le micro (enregistrement, voix, appels)");
        final MediaSource fCam = cam;
        final MediaSource fMic = mic;
        if (undecided.isEmpty()) {
            grantMedia(origin, fCam, fMic, callback);
            return;
        }
        act.askSite(origin, android.text.TextUtils.join(" et ", undecided), (allow, remember) -> {
            if (remember) {
                if (fCam != null) act.rememberSite(origin + "|cam", allow);
                if (fMic != null) act.rememberSite(origin + "|mic", allow);
            }
            if (allow) grantMedia(origin, fCam, fMic, callback);
            else {
                act.call("onPerm", origin + "|refusé");
                callback.reject();
            }
        }, callback::reject);
    }

    private void grantMedia(String origin, @Nullable MediaSource cam, @Nullable MediaSource mic, MediaCallback cb) {
        List<String> need = new ArrayList<>();
        if (cam != null) need.add(Manifest.permission.CAMERA);
        if (mic != null) {
            need.add(Manifest.permission.RECORD_AUDIO);
            need.add(Manifest.permission.MODIFY_AUDIO_SETTINGS);
        }
        act.requestAndroid(need.toArray(new String[0]), new Callback() {
            @Override
            public void grant() {
                cb.grant(cam, mic);
                String what = cam != null && mic != null ? "caméra, micro" : cam != null ? "caméra" : "micro";
                act.call("onPerm", origin + "|" + what);
            }

            @Override
            public void reject() {
                cb.reject();
            }
        });
    }

    /** Pour la dictée vocale : même décision que le micro. */
    void askMic(final String origin, final Runnable granted, final Runnable refused) {
        if (!act.allowMic) {
            refused.run();
            return;
        }
        Boolean d = act.siteDecision(origin + "|mic");
        final Runnable android = () -> act.requestAndroid(new String[]{Manifest.permission.RECORD_AUDIO}, new Callback() {
            @Override
            public void grant() {
                granted.run();
            }

            @Override
            public void reject() {
                refused.run();
            }
        });
        if (Boolean.TRUE.equals(d)) {
            android.run();
            return;
        }
        if (Boolean.FALSE.equals(d)) {
            refused.run();
            return;
        }
        act.askSite(origin, "le micro pour la dictée vocale", (allow, remember) -> {
            if (remember) act.rememberSite(origin + "|mic", allow);
            if (allow) android.run();
            else refused.run();
        }, refused);
    }

    static boolean needsNotifPermission() {
        return Build.VERSION.SDK_INT >= 33;
    }
}
