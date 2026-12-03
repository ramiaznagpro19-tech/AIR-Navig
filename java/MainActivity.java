package app.airnavig;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.util.Log;
import android.util.Rational;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.BasicSelectionActionDelegate;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.MediaSession;
import org.mozilla.geckoview.PictureInPictureController;
import org.mozilla.geckoview.StorageController;
import org.mozilla.geckoview.TranslationsController;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebRequestError;
import org.mozilla.geckoview.WebResponse;

/**
 * AIR Navig — navigateur de la marque AIR, créé par Rami, un peu passionné de développement.
 *
 * <p>Moteur : GeckoView, le moteur Gecko de Firefox pour Android (Mozilla). Plus aucun WebView : l'interface (chrome.html)
 * et les sites tournent dans Gecko. Chaque onglet a sa propre session Gecko (page, défilement et
 * formulaires gardés quand on change d'onglet), avec un aperçu réel capturé à l'écran.
 * L'interface parle à l'appli par la messagerie native de l'extension intégrée « air@airnavig.app ».
 *
 * <p>Sécurité conservée : pont réservé à la page d'interface, HTTPS en priorité, aucune erreur
 * de certificat contournable, autorisations demandées site par site, accès fichiers coupés par
 * défaut, liste de blocage d'origine documentée.
 */
public class MainActivity extends Activity {
    static final String CREATOR = "Rami";
    static final String BRAND = "AIR";
    private static final String TAG = "AIRNavig";

    private static final int BG = 0xFF000000;
    private static final int BG_LIGHT = 0xFFFFFFFF;
    private static final String[] INTERNAL_PAGES = {"home.html", "blocked.html", "error.html"};
    static final int POS_BOTTOM = 0;
    static final int POS_TOP = 1;
    static final int POS_RIGHT = 2;
    private static final int REQ_ANDROID_PERMS = 7;
    static final int REQ_FILE = 9;
    private static final int REQ_OPEN = 11;
    private static final int REQ_STORAGE = 12;
    private static final int REQ_NOTIF = 13;
    private static final int MAX_ARG = 256 * 1024;
    private static final int MAX_SYNC_ARG = 16 * 1024 * 1024;
    /** Nombre d'onglets gardés « vivants » en mémoire ; les autres sont rechargés à la demande. */
    private static final int MAX_LIVE = 5;
    static final Pattern PRIVATE_HOST = Pattern.compile("^(localhost|.+\\.localhost|127\\.\\d+\\.\\d+\\.\\d+|0\\.0\\.0\\.0|10\\.\\d+\\.\\d+\\.\\d+|192\\.168\\.\\d+\\.\\d+|172\\.(1[6-9]|2\\d|3[01])\\.\\d+\\.\\d+|169\\.254\\.\\d+\\.\\d+|\\[?::1\\]?|\\[?f[cd][0-9a-f]{2}:.*|.+\\.local|.+\\.lan|.+\\.home\\.arpa|.+\\.internal)$");

    private GeckoView chromeView;
    private GeckoView contentView;
    private GeckoSession uiSession;
    /** Session de l'onglet affiché (raccourci vers cur.s). */
    private GeckoSession content;
    private WebExtension.Port uiPort;
    private boolean uiReady;
    private final List<String> jsQueue = new ArrayList<>();

    private LinearLayout col;
    private FrameLayout root;
    private float density;
    private SharedPreferences prefs;
    private AlertDialog permDialog;
    private Prompts prompts;
    private final Handler ui = new Handler(Looper.getMainLooper());

    /* État de la page affichée (copie de l'onglet courant). */
    private String curUrl = "";
    private boolean canBack;
    private boolean canFwd;
    private boolean loading;
    private int lastProgress = -1;
    private boolean fullscreen;

    /* Autorisations globales : prudentes par défaut. Micro/caméra/position = le site peut DEMANDER (confirmation à chaque site). */
    volatile boolean allowMic = true;
    volatile boolean allowCam = true;
    volatile boolean allowGeo = true;
    volatile boolean allowPopups = false;
    volatile boolean allowDownloads = true;
    /* Fichiers locaux et sites locaux : ouverture permise par défaut (sans aucune autorisation spéciale pour eux). */
    volatile boolean allowLocal = true;
    volatile boolean adapt = true;
    private String rulesCsv = "";
    private boolean blockOn = true;

    /* Décisions par site (origine + type d'accès). En navigation privée : en mémoire seulement. */
    private final Map<String, Boolean> siteDecisions = Collections.synchronizedMap(new HashMap<String, Boolean>());
    /* Hôtes pour lesquels l'utilisateur a accepté le HTTP non chiffré. */
    private final Set<String> httpAllowed = Collections.synchronizedSet(new HashSet<String>());
    private final Set<String> grantedContent = Collections.synchronizedSet(new HashSet<String>());

    private boolean desktop = false;
    private boolean siteDark = false;
    private boolean siteForce = false;
    private boolean lightUi = false;
    private int pos = POS_BOTTOM;
    private int barSize = 120;
    private boolean barFull = false;

    /* Traduction : off, offer (proposer) ou auto. Langue cible choisie ("" = langue du téléphone). */
    private String translateMode = "offer";
    private String targetLang = "";
    /** Langues du moteur local Firefox Translations (codes de base : fr, de, zh…). */
    private static final Set<String> localFrom = Collections.synchronizedSet(new HashSet<String>());
    private static final Set<String> localTo = Collections.synchronizedSet(new HashSet<String>());
    private static boolean localLangsAsked;

    /* ======================= Onglets ======================= */

    /** Un onglet = une session Gecko (fermée quand l'onglet dort, rouverte avec son historique). */
    static final class Tab {
        final String id;
        GeckoSession s;
        String url = "";
        String title = "";
        boolean canBack, canFwd, loading;
        String state;
        String opener;
        long used;
        boolean playing;
        long vw = 16, vh = 9;
        TranslationsController.SessionTranslation.TranslationState tstate;
        boolean translated;
        boolean offered;
        boolean readerable;
        String pageLang;
        /** Adresse qui a échoué (la page d'erreur s'affiche sans adresse). */
        String errUrl;
        boolean onErrPage;  // la page d'erreur d'AIR Navig est réellement affichée
        String errPage;  // adresse data: exacte de la page d'erreur d'AIR Navig affichée (ou en cours)
        WebExtension.Port port;

        Tab(String id) {
            this.id = id;
        }
    }

    private final LinkedHashMap<String, Tab> tabs = new LinkedHashMap<>();
    private Tab cur;
    private final Map<String, String> thumbs = new HashMap<>();
    private final Map<String, String> savedStates = new HashMap<>();
    private int tabSeq;

    private String newId() {
        return "n" + Long.toString(System.currentTimeMillis(), 36) + (tabSeq++);
    }

    /* ======================= Thème ======================= */

    private void applySavedTheme() {
        if (prefs != null) applyTheme(prefs.getString("theme", "dark"));
    }

    private void applyTheme(String str) {
        boolean light = "light".equals(str);
        lightUi = light;
        int c = light ? BG_LIGHT : BG;
        Window window = getWindow();
        window.setStatusBarColor(c);
        window.setNavigationBarColor(c);
        View decor = window.getDecorView();
        int flags = decor.getSystemUiVisibility() & ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (light) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        decor.setSystemUiVisibility(flags);
        if (root != null) root.setBackgroundColor(c);
        if (chromeView != null) chromeView.coverUntilFirstPaint(c);
        if (contentView != null) contentView.coverUntilFirstPaint(c);
    }

    protected boolean incognito() {
        return false;
    }

    private void savePref(String key, Object v) {
        if (prefs == null || incognito()) return;
        SharedPreferences.Editor e = prefs.edit();
        if (v instanceof Boolean) e.putBoolean(key, (Boolean) v);
        else if (v instanceof Integer) e.putInt(key, (Integer) v);
        else e.putString(key, String.valueOf(v));
        e.apply();
    }

    boolean systemDark() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (Engine.runtime != null) Engine.runtime.configurationChanged(configuration);
        toJs("window.onSysDark&&onSysDark(" + systemDark() + ")");
    }

    String currentUrl() {
        return curUrl == null ? "" : curUrl;
    }

    Prompts prompts() {
        return prompts;
    }

    /* ======================= Création ======================= */

    @Override
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        if (incognito()) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        density = getResources().getDisplayMetrics().density;
        prefs = getSharedPreferences("air", 0);
        loadPermissions(prefs.getString("perms2", ""));
        if (!incognito()) loadSiteDecisions();
        siteDark = prefs.getBoolean("siteDark", false);
        siteForce = prefs.getBoolean("siteForce", false);
        pos = prefs.getInt("pos", POS_BOTTOM);
        barSize = pos == POS_RIGHT ? 64 : pos == POS_TOP ? 60 : 120;
        adapt = prefs.getBoolean("adapt", true);
        translateMode = prefs.getString("translate", "offer");
        targetLang = prefs.getString("trTarget", "");
        forgetSync();

        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        col = new LinearLayout(this);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
        contentView = new GeckoView(this);
        chromeView = new GeckoView(this);
        prompts = new Prompts(this);
        arrange();
        setContentView(root);
        applySavedTheme();

        Engine.live.add(this);
        Engine.front = this;
        Passwords.privateFront = incognito();
        final String initial = incomingUrl(getIntent());
        if (!incognito()) loadTabStore();
        Engine.start(this, () -> {
            if (isFinishing() || isDestroyed()) return;
            applyLook();
            createUi(initial);
            loadLocalLangs();
        });

        new Thread(() -> {
            Blocklist.ensureLoaded(getApplicationContext());
            Engine.sendHosts();
            if (!incognito()) {
                if (Blocklist.due(getApplicationContext())) Blocklist.update(getApplicationContext());
                if (Updater.due(getApplicationContext())) Updater.check(MainActivity.this, false);
            }
        }).start();
    }

    /** La synchronisation a été retirée : on efface son réglage et on rend l'accès au fichier choisi. */
    private void forgetSync() {
        String u = prefs.getString("sync_uri", null);
        if (u != null) {
            try {
                getContentResolver().releasePersistableUriPermission(Uri.parse(u),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignored) {
            }
        }
        if (prefs.contains("sync_uri") || prefs.contains("sync_pass") || prefs.contains("sync_dev")) {
            prefs.edit().remove("sync_uri").remove("sync_pass").remove("sync_name").remove("sync_last")
                    .remove("sync_err").remove("sync_dev").apply();
        }
    }

    /** Session de l'interface : la page chrome.html de l'extension intégrée. */
    private void createUi(String initial) {
        uiSession = new GeckoSession(new GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .suspendMediaWhenInactive(true)
                .build());
        uiSession.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Nullable
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(@NonNull GeckoSession s, @NonNull LoadRequest r) {
                if (r.uri.startsWith(Engine.base + "chrome.html")) return GeckoResult.allow();
                // Un lien cliqué dans l'interface s'ouvre dans la page, jamais dans l'interface.
                String sc = Uri.parse(r.uri).getScheme();
                if ("https".equals(sc) || "http".equals(sc)) ui.post(() -> navigate(r.uri));
                return GeckoResult.deny();
            }

            @Nullable
            @Override
            public GeckoResult<GeckoSession> onNewSession(@NonNull GeckoSession s, @NonNull String uri) {
                ui.post(() -> navigate(uri));
                return null;
            }
        });
        uiSession.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override
            public void onCrash(@NonNull GeckoSession s) {
                recreateSafely();
            }

            @Override
            public void onKill(@NonNull GeckoSession s) {
                recreateSafely();
            }
        });
        uiSession.setPromptDelegate(prompts);
        uiSession.setSelectionActionDelegate(new BasicSelectionActionDelegate(this));
        uiSession.getWebExtensionController().setMessageDelegate(Engine.ext, new WebExtension.MessageDelegate() {
            @Override
            public void onConnect(@NonNull WebExtension.Port port) {
                acceptUiPort(port);
            }

            @Nullable
            @Override
            public GeckoResult<Object> onMessage(@NonNull String nativeApp, @NonNull Object message,
                                                 @NonNull WebExtension.MessageSender sender) {
                return null;
            }
        }, "air_ui");
        uiSession.open(Engine.runtime);
        chromeView.setSession(uiSession);

        JSONObject init = new JSONObject();
        try {
            init.put("sysDark", systemDark());
            init.put("incog", incognito());
            init.put("pos", pos == POS_TOP ? "top" : pos == POS_RIGHT ? "right" : "bottom");
            if (incognito()) {
                String s = getIntent() == null ? null : getIntent().getStringExtra("init");
                if (s != null && s.length() <= MAX_ARG) init.put("initSettings", s);
            }
            init.put("about", about());
            init.put("translate", translateMode);
        } catch (Exception ignored) {
        }
        uiSession.loadUri(Engine.base + "chrome.html?i=" + Uri.encode(init.toString())
                + "#" + Uri.encode(initial == null ? "" : initial));
    }

    /** Adresse de l'onglet qui porte cette session (pour dire qui affiche une fenêtre). */
    String urlOf(@Nullable GeckoSession s) {
        for (Tab t : tabs.values()) if (t.s == s) return t.url == null ? "" : t.url;
        return "";
    }

    /** L'interface et elle seule peut piloter l'appli. */
    boolean ownsUi(@Nullable GeckoSession s) {
        return s != null && s == uiSession;
    }

    /** L'interface de cette activité n'est pas encore reliée. */
    boolean waitingUi() {
        return uiSession != null && uiPort == null;
    }

    void acceptUiPort(@NonNull WebExtension.Port port) {
        String from = port.sender.url;
        if (from == null || !from.startsWith(Engine.base + "chrome.html")) {
            port.disconnect();
            return;
        }
        uiPort = port;
        port.setDelegate(new WebExtension.PortDelegate() {
            @Override
            public void onPortMessage(@NonNull Object message, @NonNull WebExtension.Port p) {
                if (p != uiPort || !(message instanceof JSONObject)) return;
                JSONObject m = (JSONObject) message;
                if (m.has("ready")) {
                    Log.i(TAG, "interface prête, " + jsQueue.size() + " messages en attente");
                    uiReady = true;
                    List<String> q = new ArrayList<>(jsQueue);
                    jsQueue.clear();
                    for (String js : q) sendJs(js);
                    return;
                }
                String c = m.optString("c", "");
                if (c.isEmpty() || c.length() > 32) return;
                String a = m.optString("a", "");
                int max = "syncput".equals(c) ? MAX_SYNC_ARG : MAX_ARG;
                if (a.length() > max) a = a.substring(0, max);
                runCmd(c, a);
            }

            @Override
            public void onDisconnect(@NonNull WebExtension.Port p) {
                if (p == uiPort) {
                    uiPort = null;
                    uiReady = false;
                }
            }
        });
    }

    /* ======================= Sessions des onglets ======================= */

    private GeckoSessionSettings tabSettings() {
        return new GeckoSessionSettings.Builder()
                .usePrivateMode(incognito())
                .userAgentMode(desktop ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP : GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(desktop ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP : GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .suspendMediaWhenInactive(true)
                .build();
    }

    /** Nouvelle session (pas encore ouverte) reliée à l'onglet {@code t}. */
    private GeckoSession newSession(Tab t) {
        GeckoSession s = new GeckoSession(tabSettings());
        s.setNavigationDelegate(new Nav(t));
        s.setProgressDelegate(new Progress(t));
        s.setContentDelegate(new Content(t));
        s.setPermissionDelegate(new Perms(this));
        s.setPromptDelegate(prompts);
        s.setSelectionActionDelegate(new BasicSelectionActionDelegate(this));
        s.setMediaSessionDelegate(new Media(t));
        s.setPictureInPictureDelegate(new Pip(t));
        s.setTranslationsSessionDelegate(new Translate(t));
        if (Engine.ext != null) s.getWebExtensionController().setMessageDelegate(Engine.ext, new PageLink(t), "air_page");
        return s;
    }

    /** Rouvre la session d'un onglet endormi (avec son historique si on l'a). Renvoie true s'il faut charger son adresse. */
    private boolean wake(Tab t) {
        if (t.s != null) return false;
        t.s = newSession(t);
        t.s.open(Engine.runtime);
        String st = t.state != null ? t.state : savedStates.get(t.id);
        if (st != null) {
            try {
                t.s.restoreState(GeckoSession.SessionState.fromString(st));
                return false;
            } catch (Throwable e) {
                Log.w(TAG, "État d'onglet illisible", e);
            }
        }
        return true;
    }

    /** Endort les onglets les moins récents au-delà de MAX_LIVE. */
    private void trimLive() {
        int live = 0;
        for (Tab t : tabs.values()) if (t.s != null) live++;
        while (live > MAX_LIVE) {
            Tab old = null;
            for (Tab t : tabs.values()) {
                if (t.s == null || t == cur || t.playing) continue;
                if (old == null || t.used < old.used) old = t;
            }
            if (old == null) break;
            try {
                old.s.close();
            } catch (Throwable ignored) {
            }
            old.s = null;
            live--;
        }
    }

    /** Affiche l'onglet {@code id} (le crée s'il n'existe pas) ; charge {@code url} si l'onglet est neuf. */
    void switchTab(String id, String url) {
        if (Engine.runtime == null || id == null || id.isEmpty()) return;
        Tab t = tabs.get(id);
        if (t == null) {
            t = new Tab(id);
            tabs.put(id, t);
        }
        if (t == cur && t.s != null) {
            if (url != null && !url.isEmpty() && (t.url == null || t.url.isEmpty()) && t.state == null) navigate(url);
            return;
        }
        Tab prev = cur;
        if (prev != null && prev.s != null) {
            captureThumb(prev);
            prev.s.setActive(false);
            Engine.runtime.getWebExtensionController().setTabActive(prev.s, false);
        }
        boolean load = wake(t);
        cur = t;
        t.used = System.currentTimeMillis();
        try {
            contentView.releaseSession();
        } catch (Throwable ignored) {
        }
        contentView.setSession(t.s);
        content = t.s;
        t.s.setActive(true);
        Engine.runtime.getWebExtensionController().setTabActive(t.s, true);
        curUrl = t.url == null ? "" : t.url;
        canBack = t.canBack;
        canFwd = t.canFwd;
        loading = t.loading;
        if (load && url != null && !url.isEmpty()) navigate(url);
        else onNav();
        call("onTitle", t.title == null ? "" : t.title);
        pushTranslateState(t);
        trimLive();
    }

    private void closeTab(String id) {
        Tab t = tabs.remove(id);
        if (t == null) return;
        if (t == cur) {
            try {
                contentView.releaseSession();
            } catch (Throwable ignored) {
            }
            cur = null;
            content = null;
        }
        if (t.s != null) {
            try {
                t.s.close();
            } catch (Throwable ignored) {
            }
        }
        thumbs.remove(id);
        savedStates.remove(id);
        if (!incognito()) {
            //noinspection ResultOfMethodCallIgnored
            new File(thumbDir(), id + ".jpg").delete();
            saveTabStoreLater();
        }
    }

    /** Session pour un nouvel onglet ouvert par une page ou une extension (Gecko l'ouvre lui-même). */
    GeckoSession newTabSession(@Nullable String url, boolean active) {
        final Tab t = new Tab(newId());
        t.opener = cur == null ? null : cur.id;
        t.url = url == null ? "" : url;
        t.s = newSession(t);
        tabs.put(t.id, t);
        final GeckoSession s = t.s;
        final int[] tries = {0};
        final Runnable[] show = new Runnable[1];
        show[0] = () -> {
            if (!s.isOpen()) {
                if (tries[0]++ < 100) ui.postDelayed(show[0], 30);
                return;
            }
            try {
                call("onNewTab", new JSONObject().put("id", t.id).put("url", t.url).put("opener", t.opener == null ? "" : t.opener).put("active", active).toString());
            } catch (Exception ignored) {
            }
            if (active) switchTab(t.id, null);
        };
        ui.post(show[0]);
        return s;
    }

    /** Ouvre une adresse dans un nouvel onglet (géré par l'interface). */
    void openInNewTab(String url) {
        call("openUrl", url);
    }

    /* ======================= Aperçus des onglets ======================= */

    private File thumbDir() {
        File d = new File(getCacheDir(), "thumbs");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    /** Capture l'écran de l'onglet affiché (aperçu réel pour la liste des onglets). */
    private GeckoResult<Void> captureThumb(final Tab t) {
        final GeckoResult<Void> done = new GeckoResult<>();
        if (t == null || t != cur || t.s == null || contentView.getVisibility() != View.VISIBLE
                || contentView.getWidth() == 0 || contentView.getHeight() == 0 || fullscreen) {
            done.complete(null);
            return done;
        }
        try {
            contentView.capturePixels().accept(bmp -> {
                if (bmp != null) storeThumb(t.id, bmp);
                done.complete(null);
            }, e -> done.complete(null));
        } catch (Throwable e) {
            done.complete(null);
        }
        return done;
    }

    private void storeThumb(final String id, Bitmap bmp) {
        try {
            int w = 360;
            int h = Math.max(1, Math.round(bmp.getHeight() * (w / (float) bmp.getWidth())));
            Bitmap small = Bitmap.createScaledBitmap(bmp, w, h, true);
            int ch = Math.min(h, Math.round(w * 1.4f));
            Bitmap crop = ch < h ? Bitmap.createBitmap(small, 0, 0, w, ch) : small;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            crop.compress(Bitmap.CompressFormat.JPEG, 62, bo);
            final byte[] jpg = bo.toByteArray();
            String data = "data:image/jpeg;base64," + Base64.encodeToString(jpg, Base64.NO_WRAP);
            thumbs.put(id, data);
            call("onThumb", id, data);
            if (!incognito()) {
                new Thread(() -> {
                    try (FileOutputStream out = new FileOutputStream(new File(thumbDir(), id + ".jpg"))) {
                        out.write(jpg);
                    } catch (Exception ignored) {
                    }
                }).start();
            }
        } catch (Throwable e) {
            Log.w(TAG, "Aperçu d'onglet", e);
        }
    }

    private final Runnable thumbLater = () -> captureThumb(cur);

    /* ======================= Mémoire des onglets ======================= */

    private File tabStoreFile() {
        return new File(getFilesDir(), "tabstates.json");
    }

    private void loadTabStore() {
        try {
            File f = tabStoreFile();
            if (f.exists()) {
                byte[] b = new byte[(int) f.length()];
                try (InputStream in = new java.io.FileInputStream(f)) {
                    int off = 0, n;
                    while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
                }
                JSONObject j = new JSONObject(new String(b, StandardCharsets.UTF_8));
                for (Iterator<String> it = j.keys(); it.hasNext(); ) {
                    String k = it.next();
                    savedStates.put(k, j.getString(k));
                }
            }
            File[] list = thumbDir().listFiles();
            if (list != null) for (File t : list) {
                String n = t.getName();
                if (!n.endsWith(".jpg") || t.length() > 400_000) continue;
                byte[] b = new byte[(int) t.length()];
                try (InputStream in = new java.io.FileInputStream(t)) {
                    int off = 0, r;
                    while (off < b.length && (r = in.read(b, off, b.length - off)) > 0) off += r;
                }
                thumbs.put(n.substring(0, n.length() - 4), "data:image/jpeg;base64," + Base64.encodeToString(b, Base64.NO_WRAP));
            }
        } catch (Exception e) {
            Log.w(TAG, "Onglets enregistrés illisibles", e);
        }
    }

    private final Runnable saveTabStore = () -> {
        if (incognito()) return;
        final JSONObject j = new JSONObject();
        try {
            for (Map.Entry<String, String> e : savedStates.entrySet()) j.put(e.getKey(), e.getValue());
            for (Tab t : tabs.values()) if (t.state != null) j.put(t.id, t.state);
        } catch (Exception ignored) {
        }
        new Thread(() -> {
            try {
                File tmp = new File(getFilesDir(), "tabstates.json.tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(j.toString().getBytes(StandardCharsets.UTF_8));
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(tabStoreFile());
            } catch (Exception ignored) {
            }
        }).start();
    };

    private void saveTabStoreLater() {
        ui.removeCallbacks(saveTabStore);
        ui.postDelayed(saveTabStore, 1500);
    }

    /** L'interface donne la liste des onglets existants : on oublie les autres. */
    private void keepTabs(JSONArray ids) {
        Set<String> keep = new HashSet<>();
        for (int i = 0; i < ids.length(); i++) keep.add(ids.optString(i));
        for (String k : new ArrayList<>(savedStates.keySet())) if (!keep.contains(k)) savedStates.remove(k);
        for (String k : new ArrayList<>(thumbs.keySet())) {
            if (!keep.contains(k)) {
                thumbs.remove(k);
                //noinspection ResultOfMethodCallIgnored
                new File(thumbDir(), k + ".jpg").delete();
            }
        }
        for (String k : new ArrayList<>(tabs.keySet())) if (!keep.contains(k) && tabs.get(k) != cur) closeTab(k);
        saveTabStoreLater();
    }

    private void recreateSafely() {
        ui.post(this::recreate);
    }

    /** Lien reçu d'une autre appli : http(s), ou une page HTML / un fichier ouvert depuis un gestionnaire de fichiers. */
    private String incomingUrl(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return null;
        Uri d = intent.getData();
        if (d == null || d.getScheme() == null) return null;
        String s = d.getScheme().toLowerCase(Locale.ROOT);
        if ("http".equals(s) || "https".equals(s)) return d.toString();
        if ("content".equals(s)) {
            // Le gestionnaire de fichiers donne l'accès avec le lien (drapeau ou ClipData) : on vérifie qu'il est lisible.
            String local = copyLocal(d);
            if (local == null) notice("Ce fichier n'est pas lisible par AIR Navig");
            return local;
        }
        if ("file".equals(s)) {
            if (privateFile(d.getPath())) {
                notice("Fichier interne d'AIR Navig : ouverture refusée");
                return null;
            }
            allowLocal = true;
            if (needsFileAccess(d.getPath())) ui.postDelayed(this::requestFileAccess, 800);
            return d.toString();
        }
        return null;
    }

    /** Fichier rangé dans les données privées d'AIR Navig (profil, mots de passe, réglages…), hors pages
     *  locales que l'appli y a elle-même copiées : aucune autre appli ni aucune page ne doit pouvoir l'ouvrir. */
    boolean privateFile(@Nullable String path) {
        if (path == null) return false;
        try {
            String p = new File(path).getCanonicalPath();
            String data = new File(getApplicationInfo().dataDir).getCanonicalPath();
            String alt = "/data/data/" + getPackageName();
            if (!p.startsWith(data + "/") && !p.startsWith(alt + "/")) return false;
            String cache = getCacheDir().getCanonicalPath();
            return !(p.startsWith(cache + "/locaux/") || p.startsWith(cache + "/import/") || p.startsWith(cache + "/uploads/"));
        } catch (Exception e) {
            return true;
        }
    }

    /** Le moteur ne lit pas les liens content:// des autres applis : on copie le fichier
     *  dans le cache de l'appli et on l'ouvre en file://, que le moteur sait lire. */
    private String copyLocal(Uri d) {
        String name = null;
        try (android.database.Cursor c = getContentResolver().query(d,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
        }
        if (name == null || name.isEmpty()) name = d.getLastPathSegment();
        if (name == null || name.isEmpty()) name = "page.html";
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}\\p{Cf}]", "_").replaceAll("^[.\\s]+", "_");
        String type = getContentResolver().getType(d);
        if (!name.contains(".")) name += (type != null && type.contains("svg")) ? ".svg"
                : (type != null && type.contains("xhtml")) ? ".xhtml" : ".html";
        File dir = new File(getCacheDir(), "locaux/" + Integer.toHexString(d.toString().hashCode()));
        dir.mkdirs();
        File out = new File(dir, name);
        try (InputStream in = getContentResolver().openInputStream(d);
             OutputStream os = new FileOutputStream(out)) {
            if (in == null) return null;
            byte[] b = new byte[65536];
            int n;
            long total = 0;
            while ((n = in.read(b)) > 0) {
                total += n;
                if (total > 200L * 1024 * 1024) throw new java.io.IOException("trop gros");  // une autre appli ne peut pas remplir le téléphone
                os.write(b, 0, n);
            }
        } catch (Exception e) {
            out.delete();
            return null;
        }
        allowLocal = true;
        return Uri.fromFile(out).toString();
    }

    /** Un fichier du stockage partagé n'est lisible qu'avec l'accès aux fichiers (les fichiers de l'appli, non). */
    private boolean needsFileAccess(String path) {
        if (path == null) return false;
        if (path.startsWith(getFilesDir().getParent()) || path.startsWith(getCacheDir().getPath())) return false;
        if (Build.VERSION.SDK_INT >= 30) return !Environment.isExternalStorageManager();
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != 0;
    }

    /** Notifications des sites : Android 13+ demande l'autorisation à l'appli. */
    void requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != 0) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
        }
    }

    /** Mode sombre des sites : thème préféré annoncé aux sites + scripts de content.js. */
    private void applyLook() {
        Engine.setLook(siteDark, siteForce);
        if (Engine.runtime != null) {
            Engine.runtime.getSettings().setPreferredColorScheme(siteDark
                    ? GeckoRuntimeSettings.COLOR_SCHEME_DARK : GeckoRuntimeSettings.COLOR_SCHEME_LIGHT);
        }
    }

    private void loadPermissions(String str) {
        if (str == null || str.isEmpty()) return;
        for (String part : str.split(",")) {
            String[] kv = part.split("=");
            if (kv.length != 2) continue;
            boolean on = "1".equals(kv[1]);
            switch (kv[0]) {
                case "mic": allowMic = on; break;
                case "cam": allowCam = on; break;
                case "geo": allowGeo = on; break;
                case "popups": allowPopups = on; break;
                case "dl": allowDownloads = on; break;
                case "local": allowLocal = on; break;
                default: break;
            }
        }
    }

    private void loadSiteDecisions() {
        try {
            JSONObject j = new JSONObject(prefs.getString("sitePerms", "{}"));
            Iterator<String> it = j.keys();
            while (it.hasNext()) {
                String k = it.next();
                siteDecisions.put(k, j.getBoolean(k));
            }
        } catch (Exception ignored) {
        }
    }

    void saveSiteDecisions() {
        if (incognito()) return;
        JSONObject j;
        synchronized (siteDecisions) {
            j = new JSONObject(siteDecisions);
        }
        prefs.edit().putString("sitePerms", j.toString()).apply();
    }

    Boolean siteDecision(String key) {
        return siteDecisions.get(key);
    }

    void rememberSite(String key, boolean allow) {
        siteDecisions.put(key, allow);
        saveSiteDecisions();
    }

    int px(int i) {
        return (int) (i * density);
    }

    private void arrange() {
        if (col == null || contentView == null || chromeView == null) return;
        col.removeAllViews();
        boolean side = pos == POS_RIGHT;
        col.setOrientation(side ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cp = side ? new LinearLayout.LayoutParams(0, -1, 1f) : new LinearLayout.LayoutParams(-1, 0, 1f);
        LinearLayout.LayoutParams bp;
        if (barFull && !fullscreen) {
            bp = new LinearLayout.LayoutParams(-1, -1);
            contentView.setVisibility(View.GONE);
        } else {
            bp = side ? new LinearLayout.LayoutParams(px(barSize), -1) : new LinearLayout.LayoutParams(-1, px(barSize));
            contentView.setVisibility(View.VISIBLE);
        }
        boolean pip = Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode();
        chromeView.setVisibility(fullscreen || pip ? View.GONE : View.VISIBLE);
        if (pos == POS_TOP) {
            col.addView(chromeView, bp);
            col.addView(contentView, cp);
        } else {
            col.addView(contentView, cp);
            col.addView(chromeView, bp);
        }
    }

    private void setPos(String str) {
        int p = "top".equals(str) ? POS_TOP : "right".equals(str) ? POS_RIGHT : POS_BOTTOM;
        if (p == pos) return;
        pos = p;
        savePref("pos", p);
        barSize = p == POS_RIGHT ? 64 : p == POS_TOP ? 60 : 120;
        arrange();
    }

    private void setBar(int i) {
        if (i <= 0) {
            if (barFull) return;
            barFull = true;
            // Aperçu de la page juste avant de la cacher (liste des onglets, menu…).
            final boolean[] hidden = {false};
            final Runnable hide = () -> {
                if (hidden[0] || !barFull) return;
                hidden[0] = true;
                contentView.setVisibility(View.GONE);
                ViewGroup.LayoutParams lp = chromeView.getLayoutParams();
                lp.width = -1;
                lp.height = -1;
                chromeView.setLayoutParams(lp);
            };
            captureThumb(cur).accept(v -> hide.run(), e -> hide.run());
            ui.postDelayed(hide, 250);
            return;
        }
        barFull = false;
        barSize = Math.min(i, 2000);
        ViewGroup.LayoutParams lp = chromeView.getLayoutParams();
        if (pos == POS_RIGHT) {
            lp.width = px(barSize);
            lp.height = -1;
        } else {
            lp.width = -1;
            lp.height = px(barSize);
        }
        contentView.setVisibility(View.VISIBLE);
        chromeView.setLayoutParams(lp);
    }

    /* ======================= Interface ↔ appli ======================= */

    private JSONObject about() {
        try {
            JSONObject j = new JSONObject();
            String vn = "?";
            int vc = 0;
            try {
                android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                vn = pi.versionName;
                vc = pi.versionCode;
            } catch (Exception ignored) {
            }
            j.put("creator", CREATOR);
            j.put("brand", BRAND);
            j.put("version", vn + " (" + vc + ")");
            j.put("signer", Updater.signerFingerprint(this));
            j.put("listSource", Blocklist.SOURCE_NAME);
            j.put("listHome", Blocklist.SOURCE_HOME);
            j.put("listCount", Blocklist.hosts.size());
            j.put("listDate", Blocklist.date);
            j.put("listOrigin", Blocklist.origin);
            j.put("listSha", Blocklist.sha256);
            j.put("appUpdate", Updater.status());
            // Ancien champ « webview » : c'est désormais le moteur GeckoView.
            String gecko = org.mozilla.geckoview.BuildConfig.MOZ_APP_VERSION;
            j.put("webview", "GeckoView " + gecko + " (Mozilla)");
            j.put("engine", "GeckoView");
            j.put("gecko", gecko);
            j.put("passwords", Passwords.get(this).count());
            return j;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private void pushAbout() {
        if (uiPort == null) return;
        try {
            uiPort.postMessage(new JSONObject().put("about", about()));
        } catch (Exception ignored) {
        }
    }

    void runCmd(String c, String a) {
        try {
            switch (c) {
                case "theme":
                    applyTheme(a);
                    savePref("theme", a);
                    break;
                case "go":
                    navigate(a);
                    break;
                case "tab":
                    tabCmd(new JSONObject(a));
                    break;
                case "back":
                    if (canBack && content != null) content.goBack();
                    break;
                case "fwd":
                    if (canFwd && content != null) content.goForward();
                    break;
                case "reload":
                    if (content != null) content.reload();
                    break;
                case "stop":
                    if (content != null) content.stop();
                    break;
                case "bar":
                    setBar(Integer.parseInt(a));
                    break;
                case "pos":
                    setPos(a);
                    break;
                case "dark":
                    setDark("1".equals(a));
                    break;
                case "force": {
                    boolean on = "1".equals(a);
                    if (on != siteForce) {
                        siteForce = on;
                        savePref("siteForce", on);
                        applyLook();
                        if (content != null) content.reload();
                    }
                    break;
                }
                case "incognito": {
                    Intent i = new Intent(this, IncognitoActivity.class);
                    i.putExtra("init", a);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
                    startActivity(i);
                    break;
                }
                case "toast":
                    Toast.makeText(this, a.length() > 200 ? a.substring(0, 200) : a, Toast.LENGTH_SHORT).show();
                    break;
                case "block":
                    blockOn = "1".equals(a);
                    Engine.setBlock(blockOn);
                    break;
                case "rules": {
                    List<String> ok = new ArrayList<>();
                    for (String r : a.split(",")) {
                        String t = r.trim().toLowerCase(Locale.ROOT);
                        if (t.matches("^\\.[a-z0-9.-]{3,253}$")) ok.add(t.substring(1));
                        if (ok.size() >= 5000) break;
                    }
                    rulesCsv = android.text.TextUtils.join(",", ok);
                    Engine.setRules(rulesCsv);
                    break;
                }
                case "perms": {
                    boolean wasLocal = allowLocal;
                    loadPermissions(a);
                    savePref("perms2", a);
                    if (allowLocal && !wasLocal) requestFileAccess();
                    break;
                }
                case "forgetperms":
                    siteDecisions.clear();
                    saveSiteDecisions();
                    httpAllowed.clear();
                    Engine.runtime.getStorageController().clearData(StorageController.ClearFlags.PERMISSIONS);
                    notice("Autorisations des sites oubliées");
                    break;
                case "sandbox": {
                    if (!a.startsWith("https://") && !a.startsWith("http://")) break;
                    Intent i = new Intent(this, SandboxActivity.class);
                    i.putExtra("url", a);
                    startActivity(i);
                    break;
                }
                case "desktop": {
                    boolean on = !a.isEmpty();
                    if (on != desktop) {
                        desktop = on;
                        for (Tab t : tabs.values()) {
                            if (t.s == null) continue;
                            t.s.getSettings().setUserAgentMode(on ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP : GeckoSessionSettings.USER_AGENT_MODE_MOBILE);
                            t.s.getSettings().setViewportMode(on ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP : GeckoSessionSettings.VIEWPORT_MODE_MOBILE);
                        }
                        if (content != null) content.reload();
                    }
                    break;
                }
                case "adapt": {
                    boolean on = "1".equals(a);
                    if (on != adapt) {
                        adapt = on;
                        savePref("adapt", on);
                        Engine.runtime.getSettings().setFontInflationEnabled(on);
                        if (content != null) content.reload();
                    }
                    break;
                }
                case "clear":
                    Engine.runtime.getStorageController().clearData(StorageController.ClearFlags.ALL);
                    for (Tab t : tabs.values()) if (t.s != null) t.s.purgeHistory();
                    siteDecisions.clear();
                    saveSiteDecisions();
                    httpAllowed.clear();
                    break;
                case "openfile":
                    openLocalFile();
                    break;
                case "share": {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("text/plain");
                    i.putExtra(Intent.EXTRA_TEXT, a);
                    startActivity(Intent.createChooser(i, null));
                    break;
                }
                case "exit":
                    finish();
                    break;
                case "updlist":
                    if (incognito()) break;
                    notice("Mise à jour de la liste de blocage…");
                    new Thread(() -> {
                        String m = Blocklist.update(getApplicationContext());
                        notice(m);
                        runOnUiThread(() -> {
                            pushAbout();
                            toJs("window.onAbout&&onAbout()");
                        });
                    }).start();
                    break;
                case "update":
                    new Thread(() -> Updater.check(MainActivity.this, true)).start();
                    break;
                /* ----- Nouveautés ----- */
                case "passwords":
                    startActivity(new Intent(this, PasswordsActivity.class));
                    break;
                case "sync":
                case "syncput":
                    // Synchronisation retirée.
                    break;
                case "addons":
                    Addons.cmd(this, a.startsWith("{") ? new JSONObject(a) : new JSONObject().put("op", a));
                    break;
                case "reader":
                    toggleReader();
                    break;
                case "pip":
                    requestPip(true);
                    break;
                case "translate":
                    translateCmd(a);
                    break;
                case "navcheck":
                    onNavCheck(new JSONObject(a));
                    break;
                case "probeverdict":
                    onProbeVerdict(new JSONObject(a));
                    break;
                case "probe": {
                    // Tester un site à la demande (menu) sans l'ouvrir.
                    final String u = a;
                    if (!u.startsWith("http://") && !u.startsWith("https://")) break;
                    call("onProbeStart", Uri.parse(u).getHost());
                    Probe.run(this, u, facts -> toJs("window.probeReport&&probeReport(" + facts.toString() + ")"));
                    break;
                }
                case "find":
                    if (content != null && !a.isEmpty()) content.getFinder().find(a, 0);
                    break;
                default:
                    // Commandes inconnues ou retirées : ignorées.
                    break;
            }
        } catch (Exception e) {
            Log.w(TAG, "Commande " + c, e);
        }
    }

    /** Commandes d'onglets : {op: switch|close|closeall|keep|thumbs, id, url, ids}. */
    private void tabCmd(JSONObject m) {
        switch (m.optString("op")) {
            case "switch":
                switchTab(m.optString("id"), m.optString("url", ""));
                break;
            case "close":
                closeTab(m.optString("id"));
                break;
            case "keep": {
                JSONArray ids = m.optJSONArray("ids");
                if (ids != null) keepTabs(ids);
                break;
            }
            case "thumbs":
                captureThumb(cur).accept(v -> {
                    for (Map.Entry<String, String> e : thumbs.entrySet()) call("onThumb", e.getKey(), e.getValue());
                }, e -> { });
                break;
            default:
                break;
        }
    }

    /* ======================= Navigation sûre ======================= */

    boolean isInternal(String u) {
        String base = Engine.base;
        if (u == null || base == null || !u.startsWith(base) || u.contains("..") || u.contains("%2e") || u.contains("%2E")) return false;
        String rest = u.substring(base.length());
        for (String p : INTERNAL_PAGES) {
            if (rest.equals(p) || rest.startsWith(p + "#") || rest.startsWith(p + "?")) return true;
        }
        return false;
    }

    /** Page d'une autre extension (options, fenêtre…), jamais celle de l'interface d'AIR Navig. */
    private boolean isOtherExtension(String u) {
        return u != null && u.startsWith("moz-extension://") && (Engine.base == null || !u.startsWith(Engine.base));
    }

    private boolean contentAllowed(String u) {
        if (grantedContent.contains(u)) return true;
        try {
            for (UriPermission p : getContentResolver().getPersistedUriPermissions()) {
                if (p.isReadPermission() && p.getUri().toString().equals(u)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    static boolean isPrivateHost(@Nullable String h) {
        return h != null && PRIVATE_HOST.matcher(h.toLowerCase(Locale.ROOT)).matches();
    }

    /** Toute navigation demandée par l'interface passe par ici : liste blanche de schémas. HTTPS en priorité (géré par Gecko). */
    void navigate(String url) {
        if (url == null) return;
        // Pas encore d'onglet affiché : l'interface en choisit un juste après (switchTab).
        if (content == null) return;
        url = url.trim();
        if (url.isEmpty()) return;
        Uri u = Uri.parse(url);
        String s = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        switch (s) {
            case "https":
            case "http":
                content.loadUri(url);
                return;
            case "moz-extension":
                if (isInternal(url) || isOtherExtension(url)) content.loadUri(url);
                return;
            case "file":
                if (!allowLocal) {
                    askLocalFiles(url);
                    return;
                }
                if (needsFileAccess(u.getPath())) requestFileAccess();
                content.loadUri(url);
                return;
            case "content":
                if (contentAllowed(url)) content.loadUri(url);
                else notice("Fichier non autorisé : ouvre-le avec « Fichier HTML »");
                return;
            case "about":
                if ("about:blank".equals(url) || url.startsWith("about:reader?")) content.loadUri(url);
                return;
            default:
                // javascript:, data:, intent:, blob:… refusés depuis la barre d'adresse.
        }
    }

    private void askLocalFiles(final String url) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle("Ouvrir les fichiers du téléphone ?")
                .setMessage("Les fichiers locaux (file://) sont désactivés par sécurité. Les activer permet d'ouvrir tes pages HTML, PDF et dossiers (file:///sdcard/…). Tu pourras les couper dans Autorisations.")
                .setPositiveButton("Activer", (d, w) -> {
                    toJs("window.setPerm&&setPerm('local',true)");
                    allowLocal = true;
                    requestFileAccess();
                    if (content != null) content.loadUri(url);
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    /** Accès aux fichiers du stockage partagé pour file:// (Android 11+ : « accès à tous les fichiers »). */
    private void requestFileAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (Environment.isExternalStorageManager() || isFinishing()) return;
            new AlertDialog.Builder(this)
                    .setTitle("Accès aux fichiers")
                    .setMessage("Pour ouvrir les fichiers de ton téléphone (file:///sdcard/…), Android demande l'autorisation « Accès à tous les fichiers ». Les fichiers que tu ouvres avec « Fichier HTML » marchent sans elle.")
                    .setPositiveButton("Ouvrir les réglages", (d, w) -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
                        } catch (Exception e) {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                            } catch (Exception ignored) {
                            }
                        }
                    })
                    .setNegativeButton("Plus tard", null)
                    .show();
        } else if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != 0) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_STORAGE);
        }
    }

    private void setDark(boolean on) {
        if (on == siteDark) return;
        siteDark = on;
        savePref("siteDark", on);
        applyLook();
        if (content != null) content.reload();
    }

    private void openLocalFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/html", "application/xhtml+xml", "text/plain", "image/*", "application/pdf", "image/svg+xml"});
        try {
            startActivityForResult(i, REQ_OPEN);
        } catch (ActivityNotFoundException e) {
            call("onNotice", "Aucun gestionnaire de fichiers disponible");
        }
    }

    /** Ouvre un lien dans une autre appli, après confirmation, sans jamais cibler un composant précis. */
    void openExternal(final Intent intent, String label) {
        if (intent == null) return;
        intent.setComponent(null);
        intent.setSelector(null);
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.setFlags(intent.getFlags() & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
        if (getPackageName().equals(intent.getPackage())) return;
        Uri d = intent.getData();
        if (d != null && d.getScheme() != null) {
            String s = d.getScheme().toLowerCase(Locale.ROOT);
            if (s.equals("file") || s.equals("content") || s.equals("javascript") || s.equals("air")) return;
        }
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle("Ouvrir dans une autre appli ?")
                .setMessage(label.length() > 300 ? label.substring(0, 300) + "…" : label)
                .setPositiveButton("Ouvrir", (dlg, w) -> {
                    try {
                        startActivity(intent);
                    } catch (Exception e) {
                        call("onNotice", "Aucune appli ne peut ouvrir ce lien");
                    }
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    void notice(final String m) {
        runOnUiThread(() -> call("onNotice", m));
    }

    /** Exécute du JavaScript dans l'interface (file d'attente tant qu'elle n'est pas prête). */
    void toJs(String js) {
        if (uiPort != null && uiReady) sendJs(js);
        else if (jsQueue.size() < 300) jsQueue.add(js);
    }

    private void sendJs(String js) {
        try {
            uiPort.postMessage(new JSONObject().put("js", js));
        } catch (Exception ignored) {
        }
    }

    void call(String fn, String arg) {
        toJs(fn + "(" + JSONObject.quote(arg == null ? "" : arg) + ")");
    }

    void call(String fn, String a1, String a2) {
        toJs("window." + fn + "&&" + fn + "(" + JSONObject.quote(a1 == null ? "" : a1) + "," + JSONObject.quote(a2 == null ? "" : a2) + ")");
    }

    private void onNav() {
        toJs("onNav(" + JSONObject.quote(curUrl == null ? "" : curUrl) + "," + canBack + "," + canFwd + "," + loading + ")");
    }

    /** Traqueurs bloqués par background.js (par lots). */
    void onBlocked(JSONArray list) {
        toJs("onBlockedBatch(" + list.toString() + ")");
    }

    /**
     * Page d'erreur autonome (data:) : GeckoView affiche la page renvoyée par onLoadError sans son adresse,
     * donc tout le contenu doit être dans la page elle-même.
     */
    String errorPage(String kind, String url) {
        return errorHtml(kind, url, lightUi, false);
    }

    /** Type de page d'erreur selon l'erreur Gecko. */
    static String errorKind(WebRequestError error, String url) {
        boolean local = isPrivateHost(Uri.parse(url == null ? "" : url).getHost());
        if (error.category == WebRequestError.ERROR_CATEGORY_SAFEBROWSING) {
            return error.code == WebRequestError.ERROR_SAFEBROWSING_PHISHING_URI ? "phishing" : "malware";
        }
        if (error.code == WebRequestError.ERROR_SECURITY_BAD_CERT || error.code == WebRequestError.ERROR_SECURITY_SSL) return local ? "local" : "ssl";
        if (error.code == WebRequestError.ERROR_OFFLINE) return "offline";
        if (error.code == WebRequestError.ERROR_UNKNOWN_HOST && !local) return "dns";
        return local ? "local" : "net";
    }

    static String errorHtml(String kind, String url, boolean lightUi, boolean sandbox) {
        String[][] T = {
            {"phishing", "Site d’hameçonnage", "Ce site est connu pour voler des mots de passe ou des cartes bancaires",
                "Il figure sur la liste des sites frauduleux tenue par Google Safe Browsing et Mozilla.|Il imite souvent une banque, une administration, un réseau social ou un service de livraison.|Par sécurité, il ne s’ouvre nulle part, même dans le bac à sable.",
                "Si tu as déjà saisi un mot de passe sur ce site, change-le tout de suite."},
            {"malware", "Site malveillant", "Ce site est connu pour diffuser des logiciels dangereux",
                "Il figure sur la liste des sites dangereux tenue par Google Safe Browsing et Mozilla.|Il peut essayer d’installer des applis espionnes ou de faux antivirus.|Par sécurité, il ne s’ouvre nulle part, même dans le bac à sable.",
                "N’installe aucune appli proposée par ce site."},
            {"ssl", "Certificat non valide", "AIR Navig a coupé la connexion",
                "Le certificat de sécurité de ce site est expiré, mal configuré ou falsifié.|Quelqu’un pourrait essayer d’intercepter ce que tu envoies (mots de passe, cartes…).|Par sécurité, AIR Navig ne permet pas de contourner cette erreur.",
                "Si c’est ton propre site, corrige son certificat (ex. Let’s Encrypt). Sinon, réessaie plus tard."},
            {"local", "Rien ne répond ici", "Aucun serveur sur cette adresse locale",
                "Cette adresse est sur ton téléphone ou ton réseau local (localhost, 192.168.x.x, .local…).|Vérifie que ton serveur est lancé et qu’il écoute sur ce port, et qu’il accepte les connexions du réseau (0.0.0.0).|Sur le téléphone, « localhost » désigne le téléphone lui-même : pour ton ordinateur, utilise son adresse IP sur le Wi-Fi (ex. 192.168.1.20:3000).",
                "Lance ton serveur puis touche « Réessayer »."},
            {"offline", "Pas de connexion", "Le téléphone n’est pas connecté à Internet",
                "Vérifie le Wi-Fi ou les données mobiles.|Le mode avion est peut-être activé.", "La page se rechargera quand tu toucheras « Réessayer »."},
            {"dns", "Adresse introuvable", "Ce site n’existe pas ou l’adresse est mal écrite",
                "Vérifie l’orthographe de l’adresse.|Le site a peut-être fermé ou changé d’adresse.", "Tu peux aussi faire une recherche à la place."},
            {"net", "Page inaccessible", "AIR Navig n’a pas pu joindre ce site",
                "L’adresse est peut-être mal écrite, ou le site est en panne.|Vérifie aussi ta connexion à Internet (Wi-Fi ou données mobiles).", "Réessaie dans quelques instants."},
            {"https", "Pas de version sécurisée", "Ce site ne répond pas en HTTPS",
                "AIR Navig essaie toujours d’abord la connexion chiffrée (HTTPS).|Ce site ne la propose pas ou elle ne fonctionne pas.|En HTTP, tout ce que tu tapes peut être lu ou modifié sur le réseau.",
                "Ne saisis jamais de mot de passe ni de données bancaires sur une page en HTTP."},
        };
        String[] t = T[4];
        for (String[] x : T) if (x[0].equals(kind)) t = x;
        String u = url == null ? "" : url;
        String host = Uri.parse(u).getHost();
        boolean light = lightUi;
        StringBuilder li = new StringBuilder();
        for (String r : t[3].split("\\|")) li.append("<li>").append(html(r)).append("</li>");
        boolean blocked = "phishing".equals(kind) || "malware".equals(kind);
        String retry = !blocked && (u.startsWith("http://") || u.startsWith("https://") || u.startsWith("file:"))
                ? "<a class=\"btn safe\" href=\"" + html(u) + "\">Réessayer</a>" : "";
        String http = "https".equals(kind) && u.startsWith("http://")
                ? "<a class=\"btn warn\" href=\"air://insecure?u=" + html(Uri.encode(u)) + "\">Continuer en HTTP (non chiffré)</a>" : "";
        boolean red = "ssl".equals(kind) || "https".equals(kind) || blocked;
        String doc = "<!doctype html><html lang=\"fr\" class=\"" + (light ? "light" : "") + "\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>" + html(t[1]) + "</title><style>"
                + "*{box-sizing:border-box}html,body{margin:0;min-height:100%;background:#000;color:#fff;font-family:system-ui,-apple-system,Roboto,sans-serif}"
                + "body{display:flex;flex-direction:column;align-items:center;padding:7vh 20px 30px}"
                + ".brand{font-weight:800;font-size:13px;letter-spacing:.14em;color:#b9b0ff;margin-bottom:26px}"
                + ".ic{width:78px;height:78px;border-radius:24px;display:grid;place-items:center;background:" + (red ? "rgba(255,107,122,.15)" : "rgba(139,124,255,.15)") + "}"
                + ".ic svg{width:42px;height:42px;fill:none;stroke:" + (red ? "#ff6b7a" : "#8b7cff") + ";stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round}"
                + "h1{font-size:23px;margin:18px 0 6px;text-align:center}.host{color:#a9a3d9;font-weight:700;word-break:break-all;text-align:center}"
                + ".card{width:min(520px,100%);margin-top:20px;padding:14px 16px;border-radius:16px;background:#0d0d10;border:1px solid #26233a}"
                + ".card b{display:block;margin-bottom:6px}ul{margin:0;padding-left:20px;line-height:1.5;font-size:14px;color:#d8d5ea}li{margin:5px 0}"
                + ".btns{width:min(520px,100%);display:flex;flex-direction:column;gap:10px;margin-top:22px}"
                + "a.btn{display:block;text-align:center;padding:15px;border-radius:26px;font-weight:700;text-decoration:none;font-size:15px}"
                + ".safe{background:#8b7cff;color:#fff}.home{color:#c9c3ff;border:1px solid #3a3560}.warn{color:#ffc2c9;border:1px solid rgba(255,107,122,.5)}"
                + ".note{width:min(520px,100%);margin-top:14px;color:#9a96b0;font-size:12.5px;line-height:1.45;text-align:center}"
                + "html.light,html.light body{background:#fff;color:#111}html.light .card{background:#fff;border-color:#e4e1f3}html.light ul{color:#3b3850}"
                + "html.light .host{color:#5a50c8}html.light .home{color:#5a50c8;border-color:#d6d1f5}html.light .brand{color:#5a50c8}html.light .note{color:#6d6a80}"
                + "</style></head><body><div class=\"brand\">AIR NAVIG</div>"
                + "<div class=\"ic\"><svg viewBox=\"0 0 24 24\">" + (red ? "<path d=\"M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6z\"/><path d=\"M12 8v5M12 16h.01\"/>"
                    : "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M12 7v6M12 16h.01\"/>") + "</svg></div>"
                + "<h1>" + html(t[1]) + "</h1><div class=\"host\">" + html(host == null ? u : host) + "</div>"
                + "<div class=\"card\"><b>" + html(t[2]) + "</b><ul>" + li + "</ul></div>"
                + "<div class=\"btns\">" + retry + http + (sandbox ? "" : "<a class=\"btn home\" href=\"air://home\">Page d’accueil</a>") + "</div>"
                + "<div class=\"note\">" + html(t[4]) + "</div></body></html>";
        return "data:text/html;charset=utf-8;base64," + Base64.encodeToString(doc.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private static String html(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /* ======================= Délégués Gecko : sites ======================= */

    private final class Nav implements GeckoSession.NavigationDelegate {
        final Tab t;

        Nav(Tab t) {
            this.t = t;
        }

        @Override
        public void onLocationChange(@NonNull GeckoSession s, @Nullable String url,
                                     @NonNull List<GeckoSession.PermissionDelegate.ContentPermission> perms,
                                     @NonNull Boolean hasUserGesture) {
            String prev = t.url == null ? "" : t.url;
            t.onErrPage = t.errPage != null && t.errPage.equals(url);
            if (t.errUrl != null && ("about:blank".equals(url) || t.onErrPage)) url = t.errUrl;
            t.url = url == null ? "" : url;
            if (!stripHash(prev).equals(stripHash(t.url))) {
                t.translated = false;
                t.offered = false;
                t.pageLang = null;
                t.tstate = null;
            }
            if (t == cur) {
                curUrl = t.url;
                onNav();
            } else {
                tabInfo(t);
            }
        }

        @Override
        public void onCanGoBack(@NonNull GeckoSession s, boolean b) {
            t.canBack = b;
            if (t == cur) canBack = b;
        }

        @Override
        public void onCanGoForward(@NonNull GeckoSession s, boolean f) {
            t.canFwd = f;
            if (t == cur) canFwd = f;
        }

        /** Navigations décidées par les pages elles-mêmes (ou par l'appli). */
        @Nullable
        @Override
        public GeckoResult<AllowOrDeny> onLoadRequest(@NonNull GeckoSession s, @NonNull LoadRequest r) {
            final String url = r.uri;
            Uri u = Uri.parse(url);
            String sc = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            String from = t.url;
            boolean fromInternal = isInternal(from);
            switch (sc) {
                case "https":
                case "http":
                    // HTTPS en priorité : Gecko essaie d'abord https:// et revient seul en http:// si besoin.
                    // Vers un autre site : l'interface décide (ouvrir, bloquer, ou tester le site d'abord).
                    if (t == cur && needsCheck(t, url)) return checkNav(t, url, r.isRedirect);
                    return GeckoResult.allow();
                case "moz-extension":
                    if (isOtherExtension(url)) return GeckoResult.allow();
                    return isInternal(url) && (r.isDirectNavigation || fromInternal) ? GeckoResult.allow() : GeckoResult.deny();
                case "air":
                    // Liens internes : uniquement depuis les pages d'AIR Navig (ou sa page d'erreur), jamais depuis un site.
                    // Page d'erreur : seulement quand c'est vraiment elle qui est affichée (pas le site qui l'a précédée).
                    if (!fromInternal && !t.onErrPage) return GeckoResult.deny();
                    if ("insecure".equals(u.getHost())) {
                        String target = u.getQueryParameter("u");
                        if (target != null && target.startsWith("http://")) {
                            String h = Uri.parse(target).getHost();
                            if (h != null) {
                                httpAllowed.add(h.toLowerCase(Locale.ROOT));
                                ui.post(() -> s.loadUri(target));
                            }
                        }
                        return GeckoResult.deny();
                    }
                    if (t == cur) call("onAir", url);
                    return GeckoResult.deny();
                case "file":
                    // Un fichier local ne s'ouvre que si l'utilisateur l'a autorisé, et jamais depuis un site web,
                    // ni vers les données privées d'AIR Navig.
                    if (privateFile(u.getPath())) return GeckoResult.deny();
                    return allowLocal && (r.isDirectNavigation || (from != null && from.startsWith("file:")))
                            ? GeckoResult.allow() : GeckoResult.deny();
                case "content":
                    return r.isDirectNavigation && contentAllowed(url) ? GeckoResult.allow() : GeckoResult.deny();
                case "about":
                    return "about:blank".equals(url) || url.startsWith("about:reader?") ? GeckoResult.allow() : GeckoResult.deny();
                case "blob":
                    // Fichiers générés par la page elle-même (PDF, aperçus…).
                    return GeckoResult.allow();
                case "data":
                    // Seulement la page d'erreur d'AIR Navig (jamais une page data: ouverte par un site).
                    if (t.errPage != null && t.errPage.equals(url)) return GeckoResult.allow();
                    // Fichier exporté par la page (data:…) : on propose de l'enregistrer (sauf une page HTML, jamais affichée).
                    if (!url.regionMatches(true, 5, "text/html", 0, 9)) {
                        final String du = url;
                        ui.post(() -> saveDataUrl(du));
                    }
                    return GeckoResult.deny();
                case "javascript":
                case "resource":
                case "chrome":
                case "jar":
                    return GeckoResult.deny();
                case "intent":
                    try {
                        Intent i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                        String fb = i.getStringExtra("browser_fallback_url");
                        if (i.getPackage() != null && i.getPackage().equals(getPackageName())) return GeckoResult.deny();
                        if (getPackageManager().resolveActivity(i.addCategory(Intent.CATEGORY_BROWSABLE), 0) == null) {
                            if (fb != null && (fb.startsWith("https://") || fb.startsWith("http://"))) ui.post(() -> s.loadUri(fb));
                            return GeckoResult.deny();
                        }
                        openExternal(i, "Ce site veut ouvrir une autre appli.");
                    } catch (Exception ignored) {
                    }
                    return GeckoResult.deny();
                default:
                    openExternal(new Intent(Intent.ACTION_VIEW, u), "Ce site veut ouvrir : " + sc + ":");
                    return GeckoResult.deny();
            }
        }

        /** Lien target=_blank ou window.open() autorisé : nouvel onglet (window.opener garde le lien, utile aux connexions « Se connecter avec… »). */
        @Nullable
        @Override
        public GeckoResult<GeckoSession> onNewSession(@NonNull GeckoSession s, @NonNull String uri) {
            return GeckoResult.fromValue(newTabSession(uri, true));
        }

        /** Erreurs : pages d'AIR Navig. Certificat invalide = connexion toujours refusée, sans contournement. */
        @Nullable
        @Override
        public GeckoResult<String> onLoadError(@NonNull GeckoSession s, @Nullable String uri, @NonNull WebRequestError error) {
            String url = uri == null ? "" : uri;
            String kind = errorKind(error, url);
            if ("ssl".equals(kind) && t == cur) call("onNotice", "Certificat non valide : connexion bloquée");
            if (("phishing".equals(kind) || "malware".equals(kind)) && t == cur) call("onNotice", "Site frauduleux connu : bloqué");
            // Un serveur local en http:// essayé d'abord en https:// : on affiche l'adresse http.
            if ("local".equals(kind) && url.startsWith("https://")) url = "http://" + url.substring(8);
            t.errUrl = uri == null ? "" : uri;
            t.errPage = errorPage(kind, url);
            return GeckoResult.fromValue(t.errPage);
        }
    }

    private static String stripHash(String u) {
        int i = u.indexOf('#');
        return i < 0 ? u : u.substring(0, i);
    }

    /* ======================= Test des sites avant ouverture ======================= */

    private static final class PendingNav {
        final Tab t;
        final String url;
        final GeckoResult<AllowOrDeny> res;
        Runnable timeout;

        PendingNav(Tab t, String url, GeckoResult<AllowOrDeny> res) {
            this.t = t;
            this.url = url;
            this.res = res;
        }
    }

    private final Map<String, PendingNav> pendingNav = new HashMap<>();
    /** Sites testés sans problème pendant cette session de l'appli. */
    private final Set<String> testedOk = Collections.synchronizedSet(new HashSet<String>());
    private int navSeq;

    private boolean needsCheck(Tab t, String url) {
        if (!uiReady || uiPort == null) return false;
        String h = Uri.parse(url).getHost();
        if (h == null) return false;
        h = h.toLowerCase(Locale.ROOT);
        if (isPrivateHost(h) || testedOk.contains(h)) return false;
        if (h.endsWith(".translate.goog") || h.startsWith("translate.google.")) return false;
        String fh = Uri.parse(t.url == null ? "" : t.url).getHost();
        return fh == null || !fh.equalsIgnoreCase(h);
    }

    private GeckoResult<AllowOrDeny> checkNav(Tab t, String url, boolean redirect) {
        final String id = "c" + (navSeq++);
        final GeckoResult<AllowOrDeny> res = new GeckoResult<>();
        final PendingNav p = new PendingNav(t, url, res);
        pendingNav.put(id, p);
        // L'interface ne répond pas à temps : on laisse passer (jamais de page bloquée par erreur).
        p.timeout = () -> resolveNav(id, true);
        ui.postDelayed(p.timeout, 2500);
        toJs("window.checkNav?checkNav(" + JSONObject.quote(id) + "," + JSONObject.quote(url) + "," + redirect + ")"
                + ":A('navcheck',JSON.stringify({id:" + JSONObject.quote(id) + ",v:'allow'}))");
        return res;
    }

    private void resolveNav(String id, boolean allow) {
        PendingNav p = pendingNav.remove(id);
        if (p == null) return;
        if (p.timeout != null) ui.removeCallbacks(p.timeout);
        p.res.complete(allow ? AllowOrDeny.ALLOW : AllowOrDeny.DENY);
    }

    /** Réponse de l'interface : {id, v: allow | block | probe}. */
    private void onNavCheck(JSONObject m) {
        final String id = m.optString("id");
        final PendingNav p = pendingNav.get(id);
        if (p == null) return;
        switch (m.optString("v")) {
            case "block":
                resolveNav(id, false);
                break;
            case "probe": {
                if (p.timeout != null) ui.removeCallbacks(p.timeout);
                final String host = Uri.parse(p.url).getHost();
                call("onProbeStart", host == null ? p.url : host);
                p.timeout = () -> resolveNav(id, true);
                ui.postDelayed(p.timeout, 16_000);
                Probe.run(this, p.url, facts -> {
                    if (!pendingNav.containsKey(id)) return;
                    toJs("window.probeVerdict?probeVerdict(" + JSONObject.quote(id) + "," + facts.toString() + ")"
                            + ":A('probeverdict',JSON.stringify({id:" + JSONObject.quote(id) + ",ok:true}))");
                });
                break;
            }
            default:
                resolveNav(id, true);
        }
    }

    /** Verdict après le test : {id, ok, host}. */
    private void onProbeVerdict(JSONObject m) {
        String id = m.optString("id");
        boolean ok = m.optBoolean("ok", true);
        String h = m.optString("host", "");
        if (ok && !h.isEmpty()) testedOk.add(h.toLowerCase(Locale.ROOT));
        resolveNav(id, ok);
    }

    private void tabInfo(Tab t) {
        try {
            call("onTabInfo", new JSONObject().put("id", t.id).put("url", t.url).put("title", t.title).toString());
        } catch (Exception ignored) {
        }
    }

    private final class Progress implements GeckoSession.ProgressDelegate {
        final Tab t;

        Progress(Tab t) {
            this.t = t;
        }

        @Override
        public void onPageStart(@NonNull GeckoSession s, @NonNull String url) {
            t.loading = true;
            if (!url.startsWith("data:") && !"about:blank".equals(url)) t.errUrl = t.errPage = null;
            t.url = url;
            if (t != cur) return;
            loading = true;
            lastProgress = -1;
            curUrl = url;
            onNav();
        }

        @Override
        public void onPageStop(@NonNull GeckoSession s, boolean success) {
            t.loading = false;
            if (t != cur) {
                tabInfo(t);
                return;
            }
            loading = false;
            onNav();
            toJs("onProgress(100)");
            ui.removeCallbacks(thumbLater);
            ui.postDelayed(thumbLater, 900);
        }

        @Override
        public void onProgressChange(@NonNull GeckoSession s, int p) {
            if (t != cur) return;
            // La barre de progression n'est mise à jour que par paliers de 10 %.
            if (p >= 100 || p - lastProgress >= 10 || p < lastProgress) {
                lastProgress = p;
                toJs("onProgress(" + p + ")");
            }
        }

        @Override
        public void onSessionStateChange(@NonNull GeckoSession s, @NonNull GeckoSession.SessionState state) {
            t.state = state.toString();
            if (!incognito()) saveTabStoreLater();
        }
    }

    private final class Content implements GeckoSession.ContentDelegate {
        final Tab t;

        Content(Tab t) {
            this.t = t;
        }

        @Override
        public void onTitleChange(@NonNull GeckoSession s, @Nullable String title) {
            t.title = title == null ? "" : title;
            if (t == cur) call("onTitle", t.title);
            else tabInfo(t);
        }

        @Override
        public void onFullScreen(@NonNull GeckoSession s, boolean full) {
            if (t != cur) return;
            fullscreen = full;
            View decor = getWindow().getDecorView();
            if (full) {
                decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
                // La barre d'adresse disparaît : on dit toujours quel site a pris tout l'écran (anti fausse page).
                String h = Uri.parse(t.url == null ? "" : t.url).getHost();
                android.widget.Toast.makeText(MainActivity.this, (h == null || h.isEmpty() ? "Cette page" : h)
                        + " est en plein écran\nRetour pour quitter", android.widget.Toast.LENGTH_LONG).show();
            } else {
                decor.setSystemUiVisibility(0);
                applySavedTheme();
            }
            arrange();
        }

        @Override
        public void onCloseRequest(@NonNull GeckoSession s) {
            // window.close() d'une fenêtre ouverte par une page (connexion terminée…).
            if (t.opener != null) toJs("window.onTabClosed&&onTabClosed(" + JSONObject.quote(t.id) + ")");
        }

        @Override
        public void onContextMenu(@NonNull GeckoSession s, int x, int y, @NonNull ContextElement el) {
            showContextMenu(el);
        }

        @Override
        public void onExternalResponse(@NonNull GeckoSession s, @NonNull WebResponse response) {
            download(response);
        }

        @Override
        public void onCrash(@NonNull GeckoSession s) {
            restartTab(t);
        }

        @Override
        public void onKill(@NonNull GeckoSession s) {
            restartTab(t);
        }
    }

    /** Un site qui fait planter le moteur ne fait pas planter l'appli. */
    private void restartTab(Tab t) {
        final String last = t.url;
        try {
            if (t == cur) contentView.releaseSession();
            if (t.s != null) t.s.close();
        } catch (Throwable ignored) {
        }
        t.s = null;
        t.state = null;
        if (t == cur) {
            cur = null;
            content = null;
            switchTab(t.id, last);
            call("onNotice", "La page a planté et a été rechargée");
        }
    }

    /* ======================= Appui long : menu du lien / de l'image ======================= */

    private void showContextMenu(final GeckoSession.ContentDelegate.ContextElement el) {
        if (isFinishing()) return;
        final String link = el.linkUri;
        final String src = el.srcUri;
        final boolean linkOk = link != null && (link.startsWith("http://") || link.startsWith("https://"));
        final boolean imgOk = el.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE && src != null
                && (src.startsWith("http://") || src.startsWith("https://"));
        if (!linkOk && !imgOk) return;
        final List<String> labels = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        if (linkOk) {
            labels.add("Ouvrir dans un nouvel onglet");
            acts.add(() -> openInNewTab(link));
            labels.add("Ouvrir en arrière-plan");
            acts.add(() -> toJs("window.openUrlBg&&openUrlBg(" + JSONObject.quote(link) + ")"));
            labels.add("Ouvrir dans le bac à sable");
            acts.add(() -> runCmd("sandbox", link));
            labels.add("Copier l'adresse du lien");
            acts.add(() -> copyText(link));
            labels.add("Partager le lien");
            acts.add(() -> runCmd("share", link));
        }
        if (imgOk) {
            labels.add("Ouvrir l'image dans un nouvel onglet");
            acts.add(() -> openInNewTab(src));
            labels.add("Télécharger l'image");
            acts.add(() -> downloadUrl(src));
            labels.add("Copier l'adresse de l'image");
            acts.add(() -> copyText(src));
        }
        String title = linkOk ? link : src;
        new AlertDialog.Builder(this)
                .setTitle(title.length() > 90 ? title.substring(0, 90) + "…" : title)
                .setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .show();
    }

    private void copyText(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("lien", s));
            notice("Copié");
        }
    }

    private void downloadUrl(String url) {
        try {
            DownloadManager.Request q = new DownloadManager.Request(Uri.parse(url));
            String name = fileName(url, null, null);
            q.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            q.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(q);
            call("onDownload", name);
        } catch (Exception e) {
            call("onNotice", "Téléchargement impossible");
        }
    }

    /* ======================= Mode lecture ======================= */

    /* ======================= Dictée vocale (Web Speech API) ======================= */
    // Gecko n'a pas de reconnaissance vocale sur Android : content.js fournit SpeechRecognition aux sites
    // et AIR Navig utilise le service vocal du téléphone, après ton accord pour le micro.

    private android.speech.SpeechRecognizer speech;
    private Tab speechTab;
    private int speechId;

    private void speechCmd(final Tab t, @Nullable final JSONObject m) {
        if (m == null) return;
        final String op = m.optString("op");
        final int id = m.optInt("id");
        if ("start".equals(op)) {
            if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
                speechEv(t, id, "error", "service-not-allowed");
                speechEv(t, id, "end", null);
                notice("Aucun service de reconnaissance vocale sur ce téléphone (installe ou active la saisie vocale Google)");
                return;
            }
            // Dictée : seulement l'onglet affiché, appli au premier plan, et jamais pour un site http:// distant.
            if (t != cur || backgrounded || Perms.insecureRemote(Perms.origin(t.url))) {
                speechEv(t, id, "error", "not-allowed");
                speechEv(t, id, "end", null);
                return;
            }
            new Perms(this).askMic(Perms.origin(t.url), () -> startSpeech(t, id, m), () -> {
                speechEv(t, id, "error", "not-allowed");
                speechEv(t, id, "end", null);
            });
        } else if ("stop".equals(op)) {
            if (speech != null && speechId == id && speechTab == t) speech.stopListening();
        } else if ("abort".equals(op)) {
            if (speech != null && speechId == id && speechTab == t) {
                speech.cancel();
                speechEv(t, id, "end", null);
            }
        }
    }

    private void stopSpeech() {
        if (speech != null) {
            try {
                speech.cancel();
                speech.destroy();
            } catch (Throwable ignored) {
            }
            speech = null;
        }
    }

    private static JSONArray speechAlts(Bundle b) {
        JSONArray a = new JSONArray();
        java.util.ArrayList<String> list = b == null ? null : b.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION);
        float[] sc = b == null ? null : b.getFloatArray(android.speech.SpeechRecognizer.CONFIDENCE_SCORES);
        if (list != null) for (int i = 0; i < list.size(); i++) {
            try {
                a.put(new JSONObject().put("t", list.get(i)).put("c", sc != null && i < sc.length ? sc[i] : 0.9));
            } catch (Exception ignored) {
            }
        }
        return a;
    }

    private void startSpeech(final Tab t, final int id, JSONObject m) {
        stopSpeech();
        speech = android.speech.SpeechRecognizer.createSpeechRecognizer(this);
        speechTab = t;
        speechId = id;
        final boolean interim = m.optBoolean("interim");
        speech.setRecognitionListener(new android.speech.RecognitionListener() {
            @Override
            public void onReadyForSpeech(Bundle b) {
                speechEv(t, id, "start", null);
                speechEv(t, id, "audiostart", null);
                if (t == cur) notice("🎤 Parle maintenant…");
            }

            @Override
            public void onBeginningOfSpeech() {
                speechEv(t, id, "speechstart", null);
            }

            @Override
            public void onRmsChanged(float v) {
            }

            @Override
            public void onBufferReceived(byte[] b) {
            }

            @Override
            public void onEndOfSpeech() {
                speechEv(t, id, "speechend", null);
            }

            @Override
            public void onEvent(int type, Bundle b) {
            }

            @Override
            public void onError(int e) {
                String err;
                switch (e) {
                    case android.speech.SpeechRecognizer.ERROR_NO_MATCH:
                    case android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT: err = "no-speech"; break;
                    case android.speech.SpeechRecognizer.ERROR_NETWORK:
                    case android.speech.SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                    case android.speech.SpeechRecognizer.ERROR_SERVER: err = "network"; break;
                    case android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: err = "not-allowed"; break;
                    case android.speech.SpeechRecognizer.ERROR_AUDIO: err = "audio-capture"; break;
                    default: err = "aborted";
                }
                speechEv(t, id, "error", err);
                speechEv(t, id, "end", null);
            }

            @Override
            public void onResults(Bundle b) {
                try {
                    speechEv(t, id, "result", new JSONObject().put("alts", speechAlts(b)).put("final", true));
                } catch (Exception ignored) {
                }
                speechEv(t, id, "end", null);
            }

            @Override
            public void onPartialResults(Bundle b) {
                if (!interim) return;
                try {
                    JSONArray a = speechAlts(b);
                    if (a.length() > 0) speechEv(t, id, "result", new JSONObject().put("alts", a).put("final", false));
                } catch (Exception ignored) {
                }
            }
        });
        Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        String lang = m.optString("lang", "");
        if (!lang.isEmpty()) i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, lang);
        i.putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, interim);
        i.putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, Math.max(1, Math.min(5, m.optInt("max", 1))));
        i.putExtra(android.speech.RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        speech.startListening(i);
    }

    private void speechEv(Tab t, int id, String ev, @Nullable Object data) {
        if (t.port == null) return;
        try {
            JSONObject o = new JSONObject().put("id", id).put("ev", ev);
            if (data != null) o.put("data", data);
            t.port.postMessage(new JSONObject().put("speech", o));
        } catch (Exception ignored) {
        }
    }

    /** Liaison avec le script de la page (mode lecture). */
    private final class PageLink implements WebExtension.MessageDelegate {
        final Tab t;

        PageLink(Tab t) {
            this.t = t;
        }

        @Override
        public void onConnect(@NonNull WebExtension.Port port) {
            if (!port.sender.isTopLevel()) {
                port.disconnect();
                return;
            }
            t.port = port;
            t.readerable = false;
            port.setDelegate(new WebExtension.PortDelegate() {
                @Override
                public void onPortMessage(@NonNull Object message, @NonNull WebExtension.Port p) {
                    if (p != t.port || !(message instanceof JSONObject)) return;
                    JSONObject m = (JSONObject) message;
                    if (m.has("lang")) {
                        String l = m.optString("lang", "").trim();
                        t.pageLang = l.matches("[A-Za-z]{2,3}([-_][A-Za-z0-9]{2,8})*") ? l.replace('_', '-') : null;
                        maybeOffer(t);
                    }
                    if (m.has("speech")) {
                        speechCmd(t, m.optJSONObject("speech"));
                        return;
                    }
                    if (m.has("scan") && t == cur) {
                        JSONObject sc = m.optJSONObject("scan");
                        if (sc != null && sc.optJSONArray("scam") != null && sc.optJSONArray("scam").length() > 0) {
                            toJs("window.onScamWarn&&onScamWarn(" + sc.toString() + ")");
                        }
                    }
                    if (m.has("readerable")) {
                        t.readerable = m.optBoolean("readerable");
                        if (t == cur) toJs("window.onReaderable&&onReaderable(" + t.readerable + ")");
                    } else if (m.has("readerFail") && t == cur) {
                        notice("Pas d'article à mettre en mode lecture sur cette page");
                    } else if (m.has("reading") && t == cur) {
                        toJs("window.onReading&&onReading(true)");
                    }
                }

                @Override
                public void onDisconnect(@NonNull WebExtension.Port p) {
                    if (t.port == p) t.port = null;
                }
            });
        }

        @Nullable
        @Override
        public GeckoResult<Object> onMessage(@NonNull String nativeApp, @NonNull Object message,
                                             @NonNull WebExtension.MessageSender sender) {
            return null;
        }
    }

    /* ======================= Mode lecture ======================= */

    private void toggleReader() {
        if (cur == null || curUrl == null) return;
        if (!curUrl.startsWith("http://") && !curUrl.startsWith("https://") && !curUrl.startsWith("file:")) {
            notice("Le mode lecture fonctionne sur les articles des sites web");
            return;
        }
        if (cur.port == null) {
            // Liaison en cours de rétablissement (page restaurée…) : on réessaie un instant après.
            final Tab t = cur;
            ui.postDelayed(() -> {
                if (t != cur) return;
                if (t.port != null) toggleReader();
                else notice("Mode lecture : recharge la page puis réessaie");
            }, 800);
            return;
        }
        try {
            cur.port.postMessage(new JSONObject().put("reader", 1));
        } catch (Exception e) {
            notice("Mode lecture indisponible sur cette page");
        }
    }

    /* ======================= Vidéo en incrustation (Picture-in-Picture) ======================= */

    private final class Media implements MediaSession.Delegate {
        final Tab t;

        Media(Tab t) {
            this.t = t;
        }

        @Override
        public void onPlay(@NonNull GeckoSession s, @NonNull MediaSession m) {
            t.playing = true;
        }

        @Override
        public void onPause(@NonNull GeckoSession s, @NonNull MediaSession m) {
            t.playing = false;
        }

        @Override
        public void onStop(@NonNull GeckoSession s, @NonNull MediaSession m) {
            t.playing = false;
        }

        @Override
        public void onDeactivated(@NonNull GeckoSession s, @NonNull MediaSession m) {
            t.playing = false;
        }

        @Override
        public void onFullscreen(@NonNull GeckoSession s, @NonNull MediaSession m, boolean enabled,
                                 @Nullable MediaSession.ElementMetadata meta) {
            if (meta != null && meta.width > 0 && meta.height > 0) {
                t.vw = meta.width;
                t.vh = meta.height;
            }
        }
    }

    private final class Pip implements PictureInPictureController.SessionPictureInPicture.Delegate {
        final Tab t;

        Pip(Tab t) {
            this.t = t;
        }

        @Override
        public void onEnterPictureInPicture(@NonNull GeckoSession s, @Nullable String info) {
            if (t == cur) enterPip();
        }

        @Override
        public void onExitPictureInPicture(@NonNull GeckoSession s) {
            if (t == cur && Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode()) {
                // La vidéo a été arrêtée par la page : on revient à l'appli.
                Intent i = new Intent(MainActivity.this, MainActivity.this.getClass());
                i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                startActivity(i);
            }
        }
    }

    private void requestPip(final boolean manual) {
        if (content == null || cur == null) return;
        try {
            content.getSessionPictureInPicture().request().accept(v -> {
                if (Build.VERSION.SDK_INT >= 26 && !isInPictureInPictureMode()) enterPip();
            }, e -> {
                if (fullscreen && cur != null && cur.playing) enterPip();
                else if (manual) notice("Lance d'abord une vidéo pour la mettre en incrustation");
            });
        } catch (Throwable e) {
            if (fullscreen) enterPip();
        }
    }

    private void enterPip() {
        if (Build.VERSION.SDK_INT < 26 || isFinishing()) return;
        try {
            long w = cur == null ? 16 : cur.vw, h = cur == null ? 9 : cur.vh;
            float r = w / (float) h;
            if (r > 2.39f) { w = 239; h = 100; }
            else if (r < 1 / 2.39f) { w = 100; h = 239; }
            PictureInPictureParams p = new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational((int) Math.min(w, Integer.MAX_VALUE), (int) Math.min(h, Integer.MAX_VALUE)))
                    .build();
            chromeView.setVisibility(View.GONE);
            if (!enterPictureInPictureMode(p)) arrange();
        } catch (Throwable e) {
            arrange();
            Log.w(TAG, "Incrustation", e);
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean in, Configuration c) {
        super.onPictureInPictureModeChanged(in, c);
        if (!in && content != null) {
            try {
                content.getSessionPictureInPicture().exit();
            } catch (Throwable ignored) {
            }
        }
        arrange();
    }

    /** Quitter l'appli pendant une vidéo plein écran : elle continue en incrustation. */
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (cur != null && cur.playing && fullscreen) requestPip(false);
    }

    /* ======================= Traduction (sur l'appareil, moteur Firefox Translations) ======================= */

    private final class Translate implements TranslationsController.SessionTranslation.Delegate {
        final Tab t;

        Translate(Tab t) {
            this.t = t;
        }

        @Override
        public void onOfferTranslate(@NonNull GeckoSession s) {
            if (t.offered) return;
            t.offered = true;
            if (t != cur) return;
            if ("auto".equals(translateMode)) translateNow(t, false);
            else if ("offer".equals(translateMode)) call("onTranslateOffer", langName(docLang(t)), langName(userLang(t)));
        }

        @Override
        public void onExpectedTranslate(@NonNull GeckoSession s) {
            if (t == cur && "auto".equals(translateMode) && !t.translated) translateNow(t, false);
        }

        @Override
        public void onTranslationStateChange(@NonNull GeckoSession s,
                                             @Nullable TranslationsController.SessionTranslation.TranslationState st) {
            t.tstate = st;
            Log.i(TAG, "traduction : " + st);
            if (st != null && st.requestedTranslationPair != null) t.translated = true;
            if (t == cur) pushTranslateState(t);
            // Gecko ne propose pas toujours lui-même : on décide à partir de la langue détectée.
            maybeOffer(t);
        }
    }

    /** Langue de la page : détection de Gecko, sinon attribut lang de la page. */
    @Nullable
    private static String docLang(Tab t) {
        if (t == null) return null;
        String d = t.tstate == null || t.tstate.detectedLanguages == null ? null : t.tstate.detectedLanguages.docLangTag;
        return d != null && !d.isEmpty() ? d : t.pageLang;
    }

    /** Propose (ou fait) la traduction une seule fois par page, seulement pour les sites web. */
    private void maybeOffer(Tab t) {
        if (t == null || t.offered || t.translated || !canTranslate(t)) return;
        t.offered = true;
        if (t != cur) return;
        if ("auto".equals(translateMode)) translateNow(t, false);
        else if ("offer".equals(translateMode)) call("onTranslateOffer", langName(docLang(t)), langName(userLang(t)));
    }

    /** Langue vers laquelle traduire : celle choisie dans les réglages, sinon celle du téléphone. */
    private String userLang(Tab t) {
        if (targetLang != null && !targetLang.isEmpty()) return targetLang;
        String u = t == null || t.tstate == null || t.tstate.detectedLanguages == null ? null : t.tstate.detectedLanguages.userLangTag;
        if (u == null || u.isEmpty()) u = Locale.getDefault().getLanguage();
        return u == null || u.isEmpty() ? "fr" : u;
    }

    /** Charge une fois la liste des langues du moteur local. */
    private static void loadLocalLangs() {
        if (localLangsAsked) return;
        localLangsAsked = true;
        try {
            TranslationsController.RuntimeTranslation.listSupportedLanguages().accept(sup -> {
                if (sup == null) return;
                if (sup.fromLanguages != null) for (TranslationsController.Language l : sup.fromLanguages) localFrom.add(baseLang(l.code).toLowerCase(Locale.ROOT));
                if (sup.toLanguages != null) for (TranslationsController.Language l : sup.toLanguages) localTo.add(baseLang(l.code).toLowerCase(Locale.ROOT));
                Log.i(TAG, "traduction locale : " + localFrom.size() + " langues source, " + localTo.size() + " cibles");
            }, e -> {
                localLangsAsked = false;
                Log.w(TAG, "Langues de traduction", e);
            });
        } catch (Throwable e) {
            localLangsAsked = false;
        }
    }

    /** Chinois traditionnel et quelques variantes ne sont pas dans le moteur local. */
    private static boolean localPair(@Nullable String from, String to) {
        if (from == null || from.isEmpty()) return false;
        if (to.equalsIgnoreCase("zh-TW") || from.equalsIgnoreCase("zh-TW")) return false;
        return localFrom.contains(baseLang(from).toLowerCase(Locale.ROOT)) && localTo.contains(baseLang(to).toLowerCase(Locale.ROOT));
    }

    static String langName(@Nullable String tag) {
        if (tag == null || tag.isEmpty()) return "langue inconnue";
        if (tag.equalsIgnoreCase("zh-TW")) return "chinois traditionnel";
        if (tag.equalsIgnoreCase("zh-CN") || tag.equalsIgnoreCase("zh")) return "chinois simplifié";
        String n = Locale.forLanguageTag(tag).getDisplayLanguage(Locale.FRENCH);
        return n == null || n.isEmpty() ? tag : n;
    }

    private boolean canTranslate(Tab t) {
        if (t == null || t.url == null || !(t.url.startsWith("http://") || t.url.startsWith("https://"))) return false;
        if (t.url.contains(".translate.goog") || t.url.startsWith("https://translate.google.")) return false;
        String d = docLang(t);
        return d != null && !d.isEmpty() && !baseLang(d).equalsIgnoreCase(baseLang(userLang(t)));
    }

    private static String baseLang(String tag) {
        int i = tag.indexOf('-');
        return i > 0 ? tag.substring(0, i) : tag;
    }

    private void pushTranslateState(Tab t) {
        try {
            JSONObject j = new JSONObject();
            String d = docLang(t);
            j.put("doc", d == null ? "" : d);
            j.put("docName", langName(d));
            j.put("user", userLang(t));
            j.put("userName", langName(userLang(t)));
            j.put("google", t.url != null && t.url.contains(".translate.goog"));
            j.put("on", t.translated);
            j.put("can", canTranslate(t));
            j.put("err", t.tstate == null || t.tstate.error == null ? "" : t.tstate.error);
            call("onTranslateState", j.toString());
        } catch (Exception ignored) {
        }
    }

    private void translateNow(final Tab t, boolean manual) {
        translateTo(t, manual, userLang(t));
    }

    /**
     * Traduit la page vers {@code to}. Sur le téléphone (Firefox Translations) quand le moteur local
     * connaît les deux langues ; sinon par Google Traduction (la page lui est alors envoyée, on le signale).
     */
    private void translateTo(final Tab t, boolean manual, final String to) {
        if (t == null || t.s == null || to == null || to.isEmpty()) return;
        loadLocalLangs();
        final String from = docLang(t);
        if (from != null && !from.isEmpty() && baseLang(from).equalsIgnoreCase(baseLang(to)) && !to.equalsIgnoreCase("zh-TW")) {
            if (manual) notice("La page est déjà en " + langName(to));
            return;
        }
        TranslationsController.SessionTranslation st = t.s.getSessionTranslation();
        if (st != null && localPair(from, to)) {
            notice("Traduction de " + langName(from) + " vers " + langName(to) + " sur le téléphone… (la 1re fois, le modèle de langue est téléchargé)");
            st.translate(from, baseLang(to), new TranslationsController.SessionTranslation.TranslationOptions.Builder().downloadModel(true).build())
                    .accept(v -> {
                        t.translated = true;
                        if (t == cur) pushTranslateState(t);
                    }, e -> {
                        Log.w(TAG, "Traduction locale", e);
                        translateOnline(t, from, to);
                    });
            return;
        }
        translateOnline(t, from, to);
    }

    private void translateOnline(Tab t, @Nullable String from, String to) {
        String u = t.url;
        if (u == null || !(u.startsWith("http://") || u.startsWith("https://"))) {
            notice("Seules les pages des sites web peuvent être traduites");
            return;
        }
        // Google Traduction recharge la page depuis ses serveurs : jamais pour une page de ton réseau local,
        // ni pour une adresse qui contient un code secret (lien de connexion, de réinitialisation, jeton…).
        Uri pu = Uri.parse(u);
        if (isPrivateHost(pu.getHost()) || (pu.getQuery() != null && pu.getQuery().toLowerCase(Locale.ROOT)
                .matches("(?s).*(^|&)[^=&]*(token|code|key|secret|session|sid|auth|reset|sig|signature|password|pwd|otp|ticket)[^=&]*=.*"))) {
            notice("Page privée : elle n'est pas envoyée à Google Traduction");
            return;
        }
        String sl = from == null || from.isEmpty() ? "auto" : (from.toLowerCase(Locale.ROOT).startsWith("zh") ? from : baseLang(from));
        notice("Traduction en " + langName(to) + " par Google Traduction (cette langue n'est pas dans le traducteur du téléphone)");
        t.translated = true;
        t.s.loadUri("https://translate.google.com/translate?sl=" + Uri.encode(sl) + "&tl=" + Uri.encode(to) + "&hl=fr&u=" + Uri.encode(u));
    }

    private void translateCmd(String a) {
        if (a.startsWith("mode:")) {
            translateMode = a.substring(5);
            savePref("translate", translateMode);
            return;
        }
        if (a.startsWith("lang:")) {
            String l = a.substring(5);
            if (l.isEmpty() || l.matches("[A-Za-z]{2,3}(-[A-Za-z]{2,4})?")) {
                targetLang = l;
                savePref("trTarget", l);
                if (cur != null) pushTranslateState(cur);
            }
            return;
        }
        if (a.startsWith("do:")) {
            String l = a.substring(3);
            if (cur != null && l.matches("[A-Za-z]{2,3}(-[A-Za-z]{2,4})?")) translateTo(cur, true, l);
            return;
        }
        if (cur == null || cur.s == null) return;
        TranslationsController.SessionTranslation st = cur.s.getSessionTranslation();
        switch (a) {
            case "do":
                translateNow(cur, true);
                break;
            case "restore":
                if (cur.url != null && cur.url.contains(".translate.goog")) {
                    if (cur.canBack) cur.s.goBack();
                    cur.translated = false;
                    break;
                }
                if (st != null) st.restoreOriginalPage().accept(v -> {
                    if (cur != null) {
                        cur.translated = false;
                        pushTranslateState(cur);
                    }
                }, e -> notice("Impossible de revenir à la page d'origine"));
                break;
            case "toggle":
                if (cur.translated) translateCmd("restore");
                else translateNow(cur, true);
                break;
            case "never":
                if (st != null) st.setNeverTranslateSiteSetting(true);
                notice("Ce site ne sera plus traduit");
                break;
            default:
                break;
        }
    }

    /* ======================= Téléchargements ======================= */

    private void download(final WebResponse r) {
        Log.i("AIRNavig", "téléchargement reçu : " + r.uri + " corps=" + (r.body != null));
        String disp = header(r, "content-disposition");
        String mime = header(r, "content-type");
        if (mime != null && mime.contains(";")) mime = mime.substring(0, mime.indexOf(';')).trim();
        // Extension Firefox : installation (avec confirmation des permissions) au lieu d'un téléchargement.
        if ("application/x-xpinstall".equals(mime) || (r.uri != null && r.uri.toLowerCase(Locale.ROOT).matches("^https://[^?#]+\\.xpi([?#].*)?$"))) {
            closeQuietly(r.body);
            if (incognito()) {
                notice("Installe les extensions depuis la navigation normale");
                return;
            }
            // Seulement depuis le site officiel des extensions Firefox : un autre site ne peut pas te pousser
            // une extension (« installe ceci pour continuer »).
            String xh = Uri.parse(r.uri).getHost();
            if (xh == null || !(xh.equals("addons.mozilla.org") || xh.endsWith(".addons.mozilla.org") || xh.equals("addons.cdn.mozilla.net"))) {
                notice("Extensions : uniquement depuis addons.mozilla.org");
                return;
            }
            Addons.install(r.uri);
            return;
        }
        final Uri u = Uri.parse(r.uri);
        final String sc = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        final boolean web = "https".equals(sc) || "http".equals(sc);
        final boolean local = "file".equals(sc) || "content".equals(sc);
        if (!web && !local && !"blob".equals(sc) && !"data".equals(sc)) {
            call("onNotice", "Téléchargement non pris en charge pour ce type de lien");
            closeQuietly(r.body);
            return;
        }
        final String name = fileName(web || local ? r.uri : "telechargement", disp, mime);
        // Enregistrer un fichier : rien par défaut, on demande au site (une fois ou toujours).
        final String origin = Perms.origin(currentUrl());
        final String type = mime;
        Boolean dec = siteDecision(origin + "|dl");
        if (Boolean.FALSE.equals(dec)) {
            closeQuietly(r.body);
            notice("Téléchargement refusé pour ce site");
            return;
        }
        if (Boolean.TRUE.equals(dec)) {
            saveDownload(r, u, sc, web, local, name, type);
            return;
        }
        askSite(origin, "enregistrer un fichier sur ton téléphone : « " + name + " »", (allow, remember) -> {
            if (remember) rememberSite(origin + "|dl", allow);
            if (allow) saveDownload(r, u, sc, web, local, name, type);
            else closeQuietly(r.body);
        }, () -> closeQuietly(r.body));
    }

    /** Export d'une page en data: : décodé puis enregistré comme un téléchargement (après ta permission). */
    private void saveDataUrl(String url) {
        try {
            int comma = url.indexOf(',');
            if (comma < 0) return;
            String meta = url.substring(5, comma);
            String payload = url.substring(comma + 1);
            byte[] bytes = meta.toLowerCase(Locale.ROOT).endsWith(";base64")
                    ? android.util.Base64.decode(java.net.URLDecoder.decode(payload, "UTF-8"), android.util.Base64.DEFAULT)
                    : java.net.URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8").getBytes(StandardCharsets.UTF_8);
            String mime = meta.split(";")[0];
            if (mime.isEmpty()) mime = "text/plain";
            download(new WebResponse.Builder("data:" + mime).addHeader("Content-Type", mime)
                    .body(new java.io.ByteArrayInputStream(bytes)).build());
        } catch (Exception e) {
            notice("Export impossible");
        }
    }

    private void saveDownload(final WebResponse r, final Uri u, final String sc, final boolean web, final boolean local,
                              final String name, final String type) {
        if (Build.VERSION.SDK_INT >= 29 && (r.body != null || local)) {
            // Le fichier reçu par Gecko est écrit directement dans « Téléchargements ».
            new Thread(() -> {
                try {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    if (type != null) v.put(MediaStore.Downloads.MIME_TYPE, type);
                    v.put(MediaStore.Downloads.IS_PENDING, 1);
                    Uri dst = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (dst == null) throw new IllegalStateException();
                    InputStream src = r.body != null ? r.body
                            : "file".equals(sc) ? new java.io.FileInputStream(u.getPath()) : getContentResolver().openInputStream(u);
                    try (InputStream in = src; OutputStream out = getContentResolver().openOutputStream(dst)) {
                        if (out == null) throw new IllegalStateException();
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    v.clear();
                    v.put(MediaStore.Downloads.IS_PENDING, 0);
                    getContentResolver().update(dst, v, null, null);
                    notice("Téléchargement terminé : " + name);
                } catch (Exception e) {
                    Log.w("AIRNavig", "téléchargement : " + e);
                    notice("Téléchargement impossible");
                }
            }).start();
            call("onDownload", name);
            return;
        }
        closeQuietly(r.body);
        if (!web) {
            call("onNotice", "Téléchargement impossible sur cette version d'Android");
            return;
        }
        try {
            DownloadManager.Request q = new DownloadManager.Request(u);
            if (type != null) q.setMimeType(type);
            q.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            q.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(q);
            call("onDownload", name);
        } catch (Exception e) {
            call("onNotice", "Téléchargement impossible");
        }
    }

    /** Nom du fichier téléchargé : en-tête Content-Disposition, sinon fin de l'adresse. */
    static String fileName(String url, @Nullable String disp, @Nullable String mime) {
        String name = null;
        if (disp != null) {
            java.util.regex.Matcher m = Pattern.compile("filename\\*=(?:UTF-8|utf-8)''([^;]+)").matcher(disp);
            if (m.find()) {
                try {
                    name = java.net.URLDecoder.decode(m.group(1).trim(), "UTF-8");
                } catch (Exception ignored) {
                }
            }
            if (name == null) {
                m = Pattern.compile("filename=\"?([^\";]+)\"?").matcher(disp);
                if (m.find()) name = m.group(1).trim();
            }
        }
        if (name == null || name.isEmpty()) {
            String seg = Uri.parse(url).getLastPathSegment();
            name = seg == null || seg.isEmpty() ? "telechargement" : seg;
        }
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        // Caractères invisibles d'inversion de texte (ex. « facture‮fdp.apk » affiché « facture kpa.pdf ») : retirés.
        name = name.replaceAll("[\\p{Cf}\\u2028\\u2029]", "").replaceAll("^[.\\s]+", "");
        if (name.isEmpty()) name = "telechargement";
        if (name.length() > 120) name = name.substring(name.length() - 120);
        if (!name.contains(".") && mime != null) {
            String ext = mime.equals("application/pdf") ? "pdf" : mime.equals("application/zip") ? "zip"
                    : mime.startsWith("image/") ? mime.substring(6) : mime.equals("text/plain") ? "txt"
                    : mime.equals("text/html") ? "html" : mime.startsWith("video/") ? mime.substring(6)
                    : mime.startsWith("audio/") ? mime.substring(6) : null;
            if (ext != null && ext.matches("[a-z0-9]{1,8}")) name += "." + ext;
        }
        return name;
    }

    private static String header(WebResponse r, String name) {
        for (Map.Entry<String, String> e : r.headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }

    private static void closeQuietly(InputStream in) {
        try {
            if (in != null) in.close();
        } catch (Exception ignored) {
        }
    }

    /* ======================= Autorisations ======================= */

    interface Answer {
        void on(boolean allow, boolean remember);
    }

    /** Fenêtre de confirmation par site : rien n'est accordé sans l'accord explicite de l'utilisateur. */
    void askSite(String origin, String what, final Answer ans, final Runnable cancel) {
        if (isFinishing()) {
            cancel.run();
            return;
        }
        if (permDialog != null && permDialog.isShowing()) permDialog.dismiss();
        boolean isFile = origin.startsWith("file:") || origin.startsWith("content:");
        String host = isFile ? null : Uri.parse(origin).getHost();
        String fname = isFile ? Uri.parse(origin).getLastPathSegment() : null;
        String who = isFile ? "Ce fichier local" + (fname == null ? "" : " (" + fname + ")") : (host == null || host.isEmpty() ? origin : host);
        final boolean[] done = {false};
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(who + " demande l'accès")
                .setMessage("Ce site veut utiliser : " + what + ".\n\nN'accepte que si tu fais confiance à ce site.")
                .setPositiveButton("Autoriser cette fois", (d, w) -> {
                    done[0] = true;
                    ans.on(true, false);
                })
                .setNegativeButton("Refuser", (d, w) -> {
                    done[0] = true;
                    ans.on(false, !incognito());
                })
                .setOnDismissListener(d -> {
                    if (!done[0]) cancel.run();
                });
        if (!incognito()) {
            b.setNeutralButton("Toujours pour ce site", (d, w) -> {
                done[0] = true;
                ans.on(true, true);
            });
        }
        permDialog = b.show();
    }

    /* Demandes d'autorisations Android faites pour Gecko (caméra, micro, position). */
    private GeckoSession.PermissionDelegate.Callback androidCallback;

    void requestAndroid(String[] perms, GeckoSession.PermissionDelegate.Callback cb) {
        List<String> missing = new ArrayList<>();
        for (String p : perms) {
            // Tu as accepté : le site reçoit ce qu'il demande (position précise comprise, Android te laisse choisir « approximative »).
            if (checkSelfPermission(p) != 0 && !missing.contains(p)) missing.add(p);
            if (Manifest.permission.ACCESS_FINE_LOCATION.equals(p) && !missing.contains(Manifest.permission.ACCESS_COARSE_LOCATION)
                    && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != 0) missing.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (missing.isEmpty()) {
            cb.grant();
            return;
        }
        if (androidCallback != null) androidCallback.reject();
        androidCallback = cb;
        requestPermissions(missing.toArray(new String[0]), REQ_ANDROID_PERMS);
    }

    private static boolean hasGranted(String[] perms, int[] res, String p) {
        for (int i = 0; i < perms.length; i++) if (p.equals(perms[i]) && res[i] == 0) return true;
        return false;
    }

    @Override
    public void onRequestPermissionsResult(int code, @NonNull String[] perms, @NonNull int[] res) {
        if (code == REQ_ANDROID_PERMS && androidCallback != null) {
            // Accordé si Android a donné l'accès principal (pour la position, l'approximative suffit).
            boolean ok = res.length > 0;
            for (int i = 0; i < res.length; i++) {
                if (res[i] == 0) continue;
                if (Manifest.permission.ACCESS_FINE_LOCATION.equals(perms[i]) && hasGranted(perms, res, Manifest.permission.ACCESS_COARSE_LOCATION)) continue;
                if (Manifest.permission.MODIFY_AUDIO_SETTINGS.equals(perms[i])) continue;
                ok = false;
            }
            if (ok) androidCallback.grant();
            else androidCallback.reject();
            androidCallback = null;
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        pickerOpen = false;
        if (code == REQ_FILE) {
            prompts.onFileResult(result, data);
        } else if (code == REQ_OPEN && result == RESULT_OK && data != null && data.getData() != null) {
            Uri d = data.getData();
            if (!"content".equals(d.getScheme())) return;
            try {
                getContentResolver().takePersistableUriPermission(d, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            String local = copyLocal(d);
            if (local != null) call("openUrl", local);
            else notice("Ce fichier n'est pas lisible par AIR Navig");
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (testHook(intent)) return;
        String nk = intent.getStringExtra(WebNotifs.EXTRA);
        if (nk != null) {
            WebNotifs.clicked(nk);
            return;
        }
        String u = incomingUrl(intent);
        if (u != null) call("openUrl", u);
    }

    /** Essais automatiques (versions de test uniquement) : adb shell am start … --es airtest "js:…" ou "cmd:arg". */
    private boolean testHook(Intent intent) {
        if (intent == null || (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return false;
        String t = intent.getStringExtra("airtest");
        if (t == null) return false;
        if (t.startsWith("js:")) toJs(t.substring(3));
        else if (t.startsWith("show:")) toJs("show(" + JSONObject.quote(t.substring(5)) + ")");
        else if (t.equals("collapse")) toJs("collapse()");
        else if (t.startsWith("type:")) toJs("go(" + JSONObject.quote(t.substring(5)) + ")");
        else if (t.startsWith("install:")) Addons.install(t.substring(8));
        else if (t.startsWith("pick:")) prompts.autoPick = t.substring(5);
        else if (t.startsWith("pref:")) {
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(new File(getFilesDir(), "prefs-essai.txt"))) {
                o.write(t.substring(5).replace("=", ": ").replace(";", "\n").getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            }
        }
        else if (t.startsWith("tapext:")) toJs("(document.querySelectorAll('#extBtns .xb')[" + Integer.parseInt(t.substring(7)) + "]||{click(){}}).click()");
        else {
            int i = t.indexOf(':');
            runCmd(i < 0 ? t : t.substring(0, i), i < 0 ? "" : t.substring(i + 1));
        }
        return true;
    }

    @Override
    public void onBackPressed() {
        if (fullscreen && content != null) content.exitFullScreen();
        else toJs("onBack()");
    }

    @Override
    protected void onResume() {
        super.onResume();
        Engine.front = this;
        Passwords.privateFront = incognito();
        if (content != null) content.setActive(true);
    }

    /** Appli quittée : les sites sont en pause tout de suite, puis libérés de la mémoire (sauf vidéo/musique en cours). */
    private final Runnable backgroundTrim = () -> {
        int freed = 0;
        for (Tab t : tabs.values()) {
            if (t.s == null || t.playing) continue;
            if (t == cur) {
                try {
                    contentView.releaseSession();
                } catch (Throwable ignored) {
                }
                content = null;
            }
            try {
                t.s.close();
            } catch (Throwable ignored) {
            }
            t.s = null;
            freed++;
        }
        Log.i(TAG, "arrière-plan : " + freed + " onglet(s) libéré(s) de la mémoire");
    };
    private boolean backgrounded;
    volatile boolean pickerOpen;

    @Override
    protected void onStop() {
        super.onStop();
        boolean pip = Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode();
        if (isChangingConfigurations() || pip) return;
        if (pickerOpen) return;  // sélecteur de fichiers ouvert : la page attend le fichier
        backgrounded = true;
        stopSpeech();
        for (Tab t : tabs.values()) {
            if (t.s != null && !t.playing) t.s.setActive(false);
        }
        ui.removeCallbacks(backgroundTrim);
        ui.postDelayed(backgroundTrim, 60_000);
    }

    @Override
    protected void onStart() {
        super.onStart();
        ui.removeCallbacks(backgroundTrim);
        if (!backgrounded) return;
        backgrounded = false;
        // Retour dans l'appli : l'onglet affiché se réveille là où il en était.
        if (cur != null && cur.s == null) {
            Tab t = cur;
            cur = null;
            content = null;
            switchTab(t.id, t.url);
        } else if (cur != null) {
            cur.s.setActive(true);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (!incognito()) {
            ui.removeCallbacks(saveTabStore);
            saveTabStore.run();
        }
    }

    @Override
    protected void onDestroy() {
        if (permDialog != null && permDialog.isShowing()) permDialog.dismiss();
        Engine.live.remove(this);
        if (Engine.front == this) Engine.front = Engine.live.isEmpty() ? null : Engine.live.get(Engine.live.size() - 1);
        ui.removeCallbacksAndMessages(null);
        try {
            contentView.releaseSession();
            chromeView.releaseSession();
        } catch (Throwable ignored) {
        }
        // Fermer les sessions privées efface leurs cookies, leur cache et leur historique.
        for (Tab t : tabs.values()) {
            if (t.s != null) {
                try {
                    t.s.close();
                } catch (Throwable ignored) {
                }
            }
        }
        tabs.clear();
        if (uiSession != null) uiSession.close();
        super.onDestroy();
    }
}
