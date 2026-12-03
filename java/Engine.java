package app.airnavig;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.ContentBlocking;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.WebExtension;

/**
 * Moteur GeckoView (Mozilla) partagé par toute l'appli : Gecko ne peut exister qu'une fois par processus.
 *
 * <p>Il installe l'extension intégrée « air@airnavig.app » qui contient l'interface
 * (chrome.html), le bloqueur de traqueurs (background.js) et le mode sombre des sites (content.js).
 */
final class Engine {
    static final String EXT_ID = "air@airnavig.app";
    static final String EXT_URI = "resource://android/assets/air/";
    private static final String TAG = "AIRNavig";

    static GeckoRuntime runtime;
    static WebExtension ext;
    /** Adresse de base des pages internes : moz-extension://…/ */
    static String base;

    private static boolean starting;
    private static final List<Runnable> waiting = new ArrayList<>();
    private static final Handler ui = new Handler(Looper.getMainLooper());

    /* Liaison avec background.js (bloqueur). */
    private static WebExtension.Port bgPort;
    private static String hostsPayload;
    private static String rulesPayload = "";
    private static boolean blockOn = true;
    private static boolean lookDark;
    private static boolean lookForce;

    /** Activités ouvertes (navigation normale, privée) : reçoivent les traqueurs bloqués. */
    static final List<MainActivity> live = new ArrayList<>();
    static MainActivity front;

    private Engine() {}

    /** Démarre le moteur si besoin puis appelle {@code ready} (sur le thread principal). */
    static void start(@NonNull Context context, @NonNull Runnable ready) {
        if (base != null) {
            ready.run();
            return;
        }
        waiting.add(ready);
        if (starting) return;
        starting = true;

        boolean adapt = context.getSharedPreferences("air", 0).getBoolean("adapt", true);
        // Protections Gecko par défaut : anti-pistage standard, cookies tiers isolés par site,
        // navigation sécurisée. Aucune télémétrie ni rapport de plantage : l'appli n'active
        // ni Glean ni le gestionnaire de plantages de GeckoView.
        GeckoRuntimeSettings settings = new GeckoRuntimeSettings.Builder()
                .configFilePath(writeConfig(context))
                .remoteDebuggingEnabled(false)
                // Journal de la console JavaScript seulement dans les versions de test (débogables).
                .consoleOutput((context.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
                .aboutConfigEnabled(false)
                .fontInflation(adapt)
                // Mots de passe : Gecko détecte les formulaires, AIR Navig les garde chiffrés (Passwords).
                .loginAutofillEnabled(true)
                // Traduction sur l'appareil (Firefox Translations) : Gecko signale les pages en langue étrangère.
                .translationsOfferPopup(true)
                // Installation des extensions depuis addons.mozilla.org.
                .extensionsWebAPIEnabled(true)
                // Protections réellement activées (avant, seules les valeurs par défaut de GeckoView s'appliquaient) :
                // cookies tiers isolés par site (protection totale des cookies), traqueurs, crypto-mineurs,
                // pisteurs d'empreinte, réseaux sociaux, liens de rebond, paramètres de pistage dans les liens,
                // et listes Safe Browsing (hameçonnage, logiciels malveillants).
                .contentBlocking(new ContentBlocking.Settings.Builder()
                        .antiTracking(ContentBlocking.AntiTracking.DEFAULT | ContentBlocking.AntiTracking.STP
                                | ContentBlocking.AntiTracking.CRYPTOMINING | ContentBlocking.AntiTracking.FINGERPRINTING)
                        .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.DEFAULT)
                        .safeBrowsing(ContentBlocking.SafeBrowsing.DEFAULT)
                        .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
                        .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
                        .strictSocialTrackingProtection(true)
                        .cookiePurging(true)
                        .queryParameterStrippingEnabled(true)
                        .queryParameterStrippingPrivateBrowsingEnabled(true)
                        .bounceTrackingProtectionMode(ContentBlocking.BounceTrackingProtectionMode.BOUNCE_TRACKING_PROTECTION_MODE_ENABLED)
                        .build())
                .build();
        runtime = GeckoRuntime.create(context.getApplicationContext(), settings);
        runtime.setAutocompleteStorageDelegate(Passwords.get(context));
        runtime.setWebNotificationDelegate(new WebNotifs(context));
        Addons.init(runtime);

        // Après une mise à jour de l'appli, l'extension intégrée (interface, bloqueur…) est réinstallée :
        // GeckoView garderait sinon l'ancienne copie tant que le numéro de version du manifeste ne change pas.
        // Son identifiant ne change pas, donc ses données (favoris, réglages…) sont conservées.
        final android.content.SharedPreferences sp = context.getSharedPreferences("air", 0);
        long vc = 0;
        try {
            //noinspection deprecation : getLongVersionCode n'existe qu'à partir d'Android 9
            vc = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionCode;
        } catch (Exception ignored) {
        }
        final long appVersion = vc;
        final boolean upgraded = sp.getLong("ext_vc", -1) != appVersion;
        (upgraded ? runtime.getWebExtensionController().installBuiltIn(EXT_URI)
                : runtime.getWebExtensionController().ensureBuiltIn(EXT_URI, EXT_ID))
                .then(e -> runtime.getWebExtensionController().setAllowedInPrivateBrowsing(e, true))
                .accept(e -> {
                    if (upgraded) sp.edit().putLong("ext_vc", appVersion).apply();
                    ext = e;
                    base = e.metaData.baseUrl;
                    if (!base.endsWith("/")) base += "/";
                    e.setMessageDelegate(new BackgroundDelegate(), "air_bg");
                    // Filet de sécurité : selon la version de Gecko, les messages de l'interface
                    // peuvent arriver ici plutôt qu'au niveau de la session.
                    e.setMessageDelegate(new UiFallbackDelegate(), "air_ui");
                    starting = false;
                    List<Runnable> list = new ArrayList<>(waiting);
                    waiting.clear();
                    for (Runnable r : list) r.run();
                }, err -> Log.e(TAG, "Extension AIR introuvable", err));
    }

    /* ======================= Télémétrie coupée ======================= */

    /**
     * Réglages imposés au moteur Gecko à chaque démarrage : aucune télémétrie, aucun envoi de
     * données (Glean/FOG compris), aucune étude, aucun rapport de plantage, aucune connexion
     * de « vérification » vers les serveurs de Mozilla.
     */
    static final String[][] PRIVACY_PREFS = {
        // Télémétrie Gecko
        {"toolkit.telemetry.enabled", "false"},
        {"toolkit.telemetry.unified", "false"},
        {"toolkit.telemetry.archive.enabled", "false"},
        {"toolkit.telemetry.server", "'data:,'"},
        {"toolkit.telemetry.geckoview.streaming", "false"},
        {"toolkit.telemetry.newProfilePing.enabled", "false"},
        {"toolkit.telemetry.shutdownPingSender.enabled", "false"},
        {"toolkit.telemetry.firstShutdownPing.enabled", "false"},
        {"toolkit.telemetry.updatePing.enabled", "false"},
        {"toolkit.telemetry.bhrPing.enabled", "false"},
        {"toolkit.telemetry.dap_enabled", "false"},
        {"toolkit.telemetry.user_characteristics_ping.opt-out", "true"},
        {"toolkit.telemetry.coverage.opt-out", "true"},
        {"toolkit.coverage.opt-out", "true"},
        {"toolkit.coverage.endpoint.base", "''"},
        {"dom.security.unexpected_system_load_telemetry_enabled", "false"},
        {"browser.ping-centre.telemetry", "false"},
        // Envoi de données (Glean / FOG)
        {"datareporting.healthreport.uploadEnabled", "false"},
        {"datareporting.policy.dataSubmissionEnabled", "false"},
        {"datareporting.usage.uploadEnabled", "false"},
        // Mesure publicitaire (PPA)
        {"dom.private-attribution.submission.enabled", "false"},
        // Études et expériences à distance
        {"app.normandy.enabled", "false"},
        {"app.normandy.api_url", "''"},
        {"app.shield.optoutstudies.enabled", "false"},
        // Rapports de plantage
        {"breakpad.reportURL", "''"},
        {"browser.crashReports.unsubmittedCheck.enabled", "false"},
        {"browser.crashReports.unsubmittedCheck.autoSubmit2", "false"},
        // Connexions de vérification vers Mozilla
        {"network.captive-portal-service.enabled", "false"},
        {"network.connectivity-service.enabled", "false"},
        {"captivedetect.canonicalURL", "''"},
        {"security.certerrors.mitm.priming.enabled", "false"},
        // Navigation sécurisée gardée, sans envoi d'empreintes de fichiers à Google
        {"browser.safebrowsing.downloads.remote.enabled", "false"},
        // Compatibilité des sites
        //  - HTTPS en priorité, géré par Gecko (repli automatique en http:// si le site n'a pas https, formulaires conservés)
        {"dom.security.https_first", "true"},
        {"dom.security.https_first_schemeless", "true"},
        //  - correctifs officiels de Mozilla pour les sites cassés (interventions et « shims »)
        {"extensions.webcompat.enable_interventions", "true"},
        {"extensions.webcompat.enable_shims", "true"},
        {"extensions.webcompat.perform_injections", "true"},
        {"extensions.webcompat.perform_ua_overrides", "true"},
        //  - lecteur PDF intégré
        {"pdfjs.disabled", "false"},
        // VP8/VP9/AV1 décodés par le moteur (et non le décodeur du téléphone) : leurs images
        // peuvent alors être dessinées sur un canvas (éditeurs vidéo, captures…).
        {"media.android-media-codec.preferred", "false"},
        // Mots de passe : formulaires reconnus et remplis
        {"signon.rememberSignons", "true"},
        // Pas de remplissage automatique invisible : l'identifiant n'est proposé que quand tu touches le champ
        // (un script caché sur la page ne peut pas récupérer ton mot de passe sans action de ta part).
        {"signon.autofillForms", "false"},
        {"signon.autofillForms.http", "false"},
        {"signon.generation.enabled", "true"},
        // Traduction : moteur local Firefox Translations
        {"browser.translations.enable", "true"},
        {"browser.translations.automaticallyPopup", "true"},
        // Mode lecture
        {"reader.parse-on-load.enabled", "true"},
        // Picture-in-Picture
        {"media.videocontrols.picture-in-picture.enabled", "true"},
        // Fichiers locaux : listes de dossiers file:// lisibles
        {"network.dir.format", "2"},
        // Sites locaux en http (192.168.x.x, monpc.local…) : caméra, micro et position peuvent être DEMANDÉS
        // (sinon Gecko les cache aux pages non chiffrées). Rien n'est accordé sans ton accord.
        // Un site Internet qui veut joindre ta box ou un appareil du réseau local (192.168…, localhost)
        // doit te demander la permission (protection contre les attaques du réseau local / DNS rebinding).
        {"network.lna.enabled", "true"},
        {"network.lna.blocking", "true"},
        {"network.lna.block_trackers", "true"},
        {"media.devices.insecure.enabled", "true"},
        {"media.getusermedia.insecure.enabled", "true"},
        {"geo.security.allowinsecure", "true"},

    };

    /** Écrit le fichier de réglages lu par GeckoView au démarrage du moteur. */
    @Nullable
    private static String writeConfig(@NonNull Context context) {
        StringBuilder y = new StringBuilder("# AIR Navig : télémétrie et rapports coupés\n");
        y.append("env:\n  MOZ_CRASHREPORTER_DISABLE: '1'\n  MOZ_CRASHREPORTER_NO_REPORT: '1'\n");
        y.append("prefs:\n");
        for (String[] p : PRIVACY_PREFS) y.append("  ").append(p[0]).append(": ").append(p[1]).append('\n');
        // Essais (appli debug seulement) : réglages supplémentaires écrits par le crochet de test.
        if ((context.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            java.io.File extra = new java.io.File(context.getFilesDir(), "prefs-essai.txt");
            if (extra.exists()) try {
                for (String l : new String(java.nio.file.Files.readAllBytes(extra.toPath()), java.nio.charset.StandardCharsets.UTF_8).split("\n"))
                    if (l.contains(":")) y.append("  ").append(l.trim()).append('\n');
                Log.i(TAG, "réglages d'essai : " + extra.length());
            } catch (Exception ignored) {
            }
        }
        java.io.File f = new java.io.File(context.getFilesDir(), "air-gecko.yaml");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            out.write(y.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return f.getAbsolutePath();
        } catch (Exception e) {
            Log.e(TAG, "Réglages de confidentialité non écrits", e);
            return null;
        }
    }

    /* ======================= Bloqueur (background.js) ======================= */

    /** Envoie la liste de blocage (StevenBlack) à background.js. */
    static void sendHosts() {
        StringBuilder sb = new StringBuilder(Blocklist.hosts.size() * 20);
        for (String h : Blocklist.hosts) sb.append(h).append('\n');
        final String s = sb.toString();
        ui.post(() -> {
            hostsPayload = s;
            post(json("hosts", s));
        });
    }

    static void setRules(@NonNull String commaList) {
        rulesPayload = commaList;
        post(json("rules", commaList));
    }

    static void setBlock(boolean on) {
        blockOn = on;
        post(json("block", on));
    }

    static void setLook(boolean dark, boolean force) {
        lookDark = dark;
        lookForce = force;
        try {
            post(new JSONObject().put("look", new JSONObject().put("dark", dark).put("force", force)));
        } catch (Exception ignored) {
        }
    }

    private static JSONObject json(String k, Object v) {
        try {
            return new JSONObject().put(k, v);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static void post(JSONObject m) {
        if (bgPort != null) bgPort.postMessage(m);
    }

    private static void resendAll() {
        if (hostsPayload != null) post(json("hosts", hostsPayload));
        post(json("rules", rulesPayload));
        post(json("block", blockOn));
        setLook(lookDark, lookForce);
    }

    private static final class BackgroundDelegate implements WebExtension.MessageDelegate {
        @Override
        public void onConnect(@NonNull WebExtension.Port port) {
            Log.i(TAG, "air_bg connecté");
            bgPort = port;
            port.setDelegate(new WebExtension.PortDelegate() {
                @Override
                public void onPortMessage(@NonNull Object message, @NonNull WebExtension.Port p) {
                    if (!(message instanceof JSONObject)) return;
                    JSONArray list = ((JSONObject) message).optJSONArray("blocked");
                    if (list == null) return;
                    MainActivity a = front;
                    if (a != null) a.onBlocked(list);
                }

                @Override
                public void onDisconnect(@NonNull WebExtension.Port p) {
                    if (bgPort == p) bgPort = null;
                }
            });
            resendAll();
        }

        @Nullable
        @Override
        public GeckoResult<Object> onMessage(@NonNull String nativeApp, @NonNull Object message,
                                             @NonNull WebExtension.MessageSender sender) {
            return null;
        }
    }

    private static final class UiFallbackDelegate implements WebExtension.MessageDelegate {
        @Override
        public void onConnect(@NonNull WebExtension.Port port) {
            for (MainActivity a : live) {
                if (a.ownsUi(port.sender.session)) {
                    a.acceptUiPort(port);
                    return;
                }
            }
            // Gecko peut ne pas indiquer la session d'une page d'extension : on confie alors le port
            // à l'activité au premier plan qui attend encore son interface (l'adresse est vérifiée).
            if (port.sender.session == null) {
                for (int i = live.size() - 1; i >= 0; i--) {
                    MainActivity a = live.get(i);
                    if (a.waitingUi()) {
                        a.acceptUiPort(port);
                        return;
                    }
                }
            }
            port.disconnect();
        }

        @Nullable
        @Override
        public GeckoResult<Object> onMessage(@NonNull String nativeApp, @NonNull Object message,
                                             @NonNull WebExtension.MessageSender sender) {
            return null;
        }
    }
}
