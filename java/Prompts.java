package app.airnavig;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.net.Uri;
import android.widget.EditText;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.Autocomplete;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSession.PromptDelegate;

/**
 * Fenêtres demandées par les pages (alert, confirm, prompt, listes déroulantes, dates, fichiers…).
 * Le WebView les affichait lui-même ; avec Gecko, c'est à l'appli de les dessiner.
 */
final class Prompts implements PromptDelegate {
    private final MainActivity act;
    private GeckoResult<PromptResponse> fileResult;
    private FilePrompt filePrompt;

    Prompts(MainActivity act) {
        this.act = act;
    }

    private boolean gone() {
        return act.isFinishing() || act.isDestroyed();
    }

    /** Titre d'une fenêtre ouverte par un site : toujours le vrai site (une page ne peut pas se faire passer pour AIR Navig). */
    private String who(GeckoSession s) {
        String u = act.urlOf(s);
        String h = Uri.parse(u).getHost();
        if (u.startsWith("file:")) return "Fichier local";
        return h == null || h.isEmpty() ? "Cette page" : h;
    }

    /** Fenêtres en boucle (arnaques « votre téléphone est infecté ») : après 3 en 20 s, AIR Navig propose de les bloquer. */
    private final java.util.WeakHashMap<GeckoSession, long[]> dialogs = new java.util.WeakHashMap<>();
    private final java.util.WeakHashMap<GeckoSession, Boolean> muted = new java.util.WeakHashMap<>();

    private boolean mutedDialogs(GeckoSession s) {
        return Boolean.TRUE.equals(muted.get(s));
    }

    private void loopGuard(AlertDialog.Builder b, GeckoSession s) {
        long now = System.currentTimeMillis();
        long[] d = dialogs.get(s);
        if (d == null || now - d[1] > 20_000) d = new long[]{0, now};
        d[0]++;
        dialogs.put(s, d);
        if (d[0] >= 3) b.setNeutralButton("Bloquer ses fenêtres", (x, w) -> muted.put(s, true));
    }

    private static String clip(@Nullable String s) {
        if (s == null) return "";
        return s.length() > 1000 ? s.substring(0, 1000) + "…" : s;
    }

    @Nullable
    @Override
    public GeckoResult<PromptResponse> onAlertPrompt(@NonNull GeckoSession session, @NonNull AlertPrompt prompt) {
        if (gone() || mutedDialogs(session)) return GeckoResult.fromValue(prompt.dismiss());
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        AlertDialog.Builder b = new AlertDialog.Builder(act)
                .setTitle(who(session) + " dit :")
                .setMessage(clip(prompt.message))
                .setPositiveButton(android.R.string.ok, null)
                .setOnDismissListener(d -> res.complete(prompt.dismiss()));
        loopGuard(b, session);
        b.show();
        return res;
    }

    @Nullable
    @Override
    public GeckoResult<PromptResponse> onButtonPrompt(@NonNull GeckoSession session, @NonNull ButtonPrompt prompt) {
        final boolean mine = act.ownsUi(session);
        if (gone() || (!mine && mutedDialogs(session))) return GeckoResult.fromValue(prompt.dismiss());
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final boolean[] done = {false};
        AlertDialog.Builder bp = new AlertDialog.Builder(act);
        if (!mine) loopGuard(bp, session);
        bp
                .setTitle(mine ? "AIR Navig" : who(session) + " demande :")
                .setMessage(clip(prompt.message))
                .setPositiveButton(mine ? "Oui" : act.getString(android.R.string.ok), (d, w) -> {
                    done[0] = true;
                    res.complete(prompt.confirm(ButtonPrompt.Type.POSITIVE));
                })
                .setNegativeButton(android.R.string.cancel, (d, w) -> {
                    done[0] = true;
                    res.complete(prompt.confirm(ButtonPrompt.Type.NEGATIVE));
                })
                .setOnDismissListener(d -> {
                    if (!done[0]) res.complete(prompt.dismiss());
                })
                .show();
        return res;
    }

    @Nullable
    @Override
    public GeckoResult<PromptResponse> onTextPrompt(@NonNull GeckoSession session, @NonNull TextPrompt prompt) {
        if (gone() || mutedDialogs(session)) return GeckoResult.fromValue(prompt.dismiss());
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final EditText input = new EditText(act);
        input.setText(prompt.defaultValue == null ? "" : prompt.defaultValue);
        final boolean[] done = {false};
        AlertDialog.Builder bt = new AlertDialog.Builder(act);
        loopGuard(bt, session);
        bt
                .setTitle(who(session) + " demande :")
                .setMessage(clip(prompt.message))
                .setView(input)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    done[0] = true;
                    res.complete(prompt.confirm(input.getText().toString()));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(d -> {
                    if (!done[0]) res.complete(prompt.dismiss());
                })
                .show();
        return res;
    }

    /** Listes déroulantes <select> et menus. */
    @Nullable
    @Override
    public GeckoResult<PromptResponse> onChoicePrompt(@NonNull GeckoSession session, @NonNull ChoicePrompt prompt) {
        if (gone()) return GeckoResult.fromValue(prompt.dismiss());
        final List<ChoicePrompt.Choice> flat = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        flatten(prompt.choices, flat, labels, "");
        if (flat.isEmpty()) return GeckoResult.fromValue(prompt.dismiss());
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final boolean[] done = {false};
        String[] items = labels.toArray(new String[0]);
        AlertDialog.Builder b = new AlertDialog.Builder(act).setTitle(prompt.title);
        if (prompt.type == ChoicePrompt.Type.MULTIPLE) {
            final boolean[] checked = new boolean[flat.size()];
            for (int i = 0; i < checked.length; i++) checked[i] = flat.get(i).selected;
            b.setMultiChoiceItems(items, checked, (d, which, isChecked) -> {
                if (flat.get(which).disabled) ((AlertDialog) d).getListView().setItemChecked(which, !isChecked);
                else checked[which] = isChecked;
            });
            b.setPositiveButton(android.R.string.ok, (d, w) -> {
                done[0] = true;
                List<String> ids = new ArrayList<>();
                for (int i = 0; i < checked.length; i++) if (checked[i]) ids.add(flat.get(i).id);
                res.complete(prompt.confirm(ids.toArray(new String[0])));
            });
            b.setNegativeButton(android.R.string.cancel, null);
        } else {
            int sel = -1;
            for (int i = 0; i < flat.size(); i++) if (flat.get(i).selected) sel = i;
            b.setSingleChoiceItems(items, sel, (d, which) -> {
                ChoicePrompt.Choice c = flat.get(which);
                if (c.disabled || c.separator) return;
                done[0] = true;
                res.complete(prompt.confirm(c));
                d.dismiss();
            });
        }
        b.setOnDismissListener(d -> {
            if (!done[0]) res.complete(prompt.dismiss());
        });
        b.show();
        return res;
    }

    private static void flatten(@Nullable ChoicePrompt.Choice[] in, List<ChoicePrompt.Choice> out, List<String> labels, String indent) {
        if (in == null) return;
        for (ChoicePrompt.Choice c : in) {
            if (c.items != null) {
                // Groupe <optgroup> : son titre n'est pas sélectionnable, ses options sont décalées.
                flatten(c.items, out, labels, indent + "   ");
            } else if (!c.separator) {
                out.add(c);
                labels.add(indent + c.label);
            }
        }
    }

    @Nullable
    @Override
    public GeckoResult<PromptResponse> onColorPrompt(@NonNull GeckoSession session, @NonNull ColorPrompt prompt) {
        if (gone()) return GeckoResult.fromValue(prompt.dismiss());
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final EditText input = new EditText(act);
        input.setText(prompt.defaultValue == null ? "#000000" : prompt.defaultValue);
        final boolean[] done = {false};
        new AlertDialog.Builder(act)
                .setTitle("Couleur (#rrggbb)")
                .setView(input)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String v = input.getText().toString().trim();
                    if (!v.matches("^#[0-9a-fA-F]{6}$")) return;
                    done[0] = true;
                    res.complete(prompt.confirm(v.toLowerCase(Locale.ROOT)));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(d -> {
                    if (!done[0]) res.complete(prompt.dismiss());
                })
                .show();
        return res;
    }

    /** Champs date / heure : sélecteurs Android. */
    @Nullable
    @Override
    public GeckoResult<PromptResponse> onDateTimePrompt(@NonNull GeckoSession session, @NonNull DateTimePrompt prompt) {
        if (gone()) return GeckoResult.fromValue(prompt.dismiss());
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final boolean[] done = {false};
        final Calendar cal = Calendar.getInstance();
        String def = prompt.defaultValue == null ? "" : prompt.defaultValue;
        try {
            if (def.matches("^\\d{4}-\\d{2}-\\d{2}.*")) {
                cal.set(Integer.parseInt(def.substring(0, 4)), Integer.parseInt(def.substring(5, 7)) - 1, Integer.parseInt(def.substring(8, 10)));
            }
            int t = def.indexOf(':');
            if (t >= 2) {
                cal.set(Calendar.HOUR_OF_DAY, Integer.parseInt(def.substring(t - 2, t)));
                cal.set(Calendar.MINUTE, Integer.parseInt(def.substring(t + 1, t + 3)));
            }
        } catch (Exception ignored) {
        }
        if (prompt.type == DateTimePrompt.Type.TIME) {
            TimePickerDialog d = new TimePickerDialog(act, (v, h, m) -> {
                done[0] = true;
                res.complete(prompt.confirm(String.format(Locale.ROOT, "%02d:%02d", h, m)));
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true);
            d.setOnDismissListener(x -> {
                if (!done[0]) res.complete(prompt.dismiss());
            });
            d.show();
            return res;
        }
        DatePickerDialog d = new DatePickerDialog(act, (v, y, mo, day) -> {
            String date = String.format(Locale.ROOT, "%04d-%02d-%02d", y, mo + 1, day);
            if (prompt.type == DateTimePrompt.Type.MONTH) {
                done[0] = true;
                res.complete(prompt.confirm(String.format(Locale.ROOT, "%04d-%02d", y, mo + 1)));
            } else if (prompt.type == DateTimePrompt.Type.WEEK) {
                Calendar c = Calendar.getInstance();
                c.setMinimalDaysInFirstWeek(4);
                c.setFirstDayOfWeek(Calendar.MONDAY);
                c.set(y, mo, day);
                done[0] = true;
                res.complete(prompt.confirm(String.format(Locale.ROOT, "%04d-W%02d", c.getWeekYear(), c.get(Calendar.WEEK_OF_YEAR))));
            } else if (prompt.type == DateTimePrompt.Type.DATETIME_LOCAL) {
                done[0] = true;
                new TimePickerDialog(act, (tv, h, m) -> res.complete(prompt.confirm(date + String.format(Locale.ROOT, "T%02d:%02d", h, m))),
                        cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show();
            } else {
                done[0] = true;
                res.complete(prompt.confirm(date));
            }
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH));
        d.setOnDismissListener(x -> {
            if (!done[0]) res.complete(prompt.dismiss());
        });
        d.show();
        return res;
    }

    /** <input type="file"> : sélecteur de documents Android. */
    @Nullable
    @Override
    public GeckoResult<PromptResponse> onFilePrompt(@NonNull GeckoSession session, @NonNull FilePrompt prompt) {
        if (gone()) return GeckoResult.fromValue(prompt.dismiss());
        // Importer un fichier : rien par défaut, on demande au site (une fois ou toujours).
        final String origin = Perms.origin(act.currentUrl());
        Boolean d = act.siteDecision(origin + "|upload");
        if (Boolean.FALSE.equals(d)) return GeckoResult.fromValue(prompt.dismiss());
        if (Boolean.TRUE.equals(d)) return openPicker(prompt);
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        act.askSite(origin, prompt.type == FilePrompt.Type.FOLDER ? "importer un dossier de ton téléphone"
                        : prompt.type == FilePrompt.Type.MULTIPLE ? "importer des fichiers de ton téléphone" : "importer un fichier de ton téléphone",
                (allow, remember) -> {
                    if (remember) act.rememberSite(origin + "|upload", allow);
                    if (!allow) res.complete(prompt.dismiss());
                    else openPicker(prompt).accept(res::complete, e -> res.complete(prompt.dismiss()));
                }, () -> res.complete(prompt.dismiss()));
        return res;
    }

    private GeckoResult<PromptResponse> openPicker(@NonNull FilePrompt prompt) {
        if (fileResult != null) fileResult.complete(filePrompt.dismiss());
        if (prompt.type == FilePrompt.Type.FOLDER) {
            // Android ne donne pas un dossier au moteur : on laisse choisir plusieurs fichiers à la place.
            act.notice("Choisis les fichiers du dossier à importer");
        }
        // Sélecteur de fichiers d'Android (le même que les autres applis : Récents, Téléchargements, Galerie, Drive…).
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        String[] mimes = prompt.mimeTypes;
        if (mimes != null && mimes.length == 1 && mimes[0] != null && mimes[0].contains("/")) i.setType(mimes[0]);
        else {
            i.setType("*/*");
            if (mimes != null && mimes.length > 1) {
                List<String> ok = new ArrayList<>();
                for (String m : mimes) if (m != null && m.contains("/")) ok.add(m);
                if (!ok.isEmpty()) i.putExtra(Intent.EXTRA_MIME_TYPES, ok.toArray(new String[0]));
            }
        }
        if (prompt.type != FilePrompt.Type.SINGLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        fileResult = new GeckoResult<>();
        filePrompt = prompt;
        if (autoPick != null) {  // essais automatiques : fichier choisi d'avance
            final Intent res = new Intent().setData(Uri.fromFile(new java.io.File(autoPick)));
            autoPick = null;
            GeckoResult<PromptResponse> fr = fileResult;
            act.runOnUiThread(() -> onFileResult(Activity.RESULT_OK, res));
            return fr;
        }
        try {
            act.pickerOpen = true;
            if (i.resolveActivity(act.getPackageManager()) == null) i.setAction(Intent.ACTION_GET_CONTENT);
            act.startActivityForResult(i, MainActivity.REQ_FILE);
        } catch (Exception e) {
            act.pickerOpen = false;
            GeckoResult<PromptResponse> r = fileResult;
            fileResult = null;
            filePrompt = null;
            r.complete(prompt.dismiss());
            return r;
        }
        return fileResult;
    }

    volatile String autoPick;

    void onFileResult(int result, @Nullable Intent data) {
        if (fileResult == null) return;
        GeckoResult<PromptResponse> r = fileResult;
        FilePrompt p = filePrompt;
        fileResult = null;
        filePrompt = null;
        if (result != Activity.RESULT_OK || data == null) {
            r.complete(p.dismiss());
            return;
        }
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int k = 0; k < data.getClipData().getItemCount(); k++) uris.add(data.getClipData().getItemAt(k).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) {
            r.complete(p.dismiss());
            return;
        }
        // Le moteur lit mal les liens content:// : on copie chaque fichier choisi dans un dossier lisible.
        new Thread(() -> {
            List<Uri> files = new ArrayList<>();
            boolean local = Perms.isLocal(Perms.origin(act.currentUrl()));
            String acc = p.mimeTypes == null ? "" : String.join(",", p.mimeTypes).toLowerCase(Locale.ROOT);
            for (Uri u : uris) {
                try {
                    files.add(copyForUpload(u, acc, local));
                } catch (Throwable e) {
                    files.add(u);
                }
            }
            act.runOnUiThread(() -> {
                try {
                    if (p.type != FilePrompt.Type.SINGLE) r.complete(p.confirm(act, files.toArray(new Uri[0])));
                    else r.complete(p.confirm(act, files.get(0)));
                } catch (Exception e) {
                    act.notice("Import impossible");
                    r.complete(p.dismiss());
                }
            });
        }).start();
    }

    private Uri copyForUpload(Uri u, String accept, boolean local) {
        if (!"content".equals(u.getScheme()) && !"file".equals(u.getScheme())) return u;
        String type = act.getContentResolver().getType(u);
        if (type == null) type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                android.webkit.MimeTypeMap.getFileExtensionFromUrl(u.toString()).toLowerCase(Locale.ROOT));
        String name = null;
        try (android.database.Cursor c = act.getContentResolver().query(u,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
        }
        if (name == null || name.isEmpty()) name = u.getLastPathSegment();
        if (name == null || name.isEmpty()) name = "fichier";
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}\\p{Cf}]", "_").replaceAll("^[.\\s]+", "_");
        java.io.File dir = new java.io.File(act.getCacheDir(), "import/" + System.nanoTime());
        dir.mkdirs();
        java.io.File out = new java.io.File(dir, name);
        try (java.io.InputStream in = act.getContentResolver().openInputStream(u);
             java.io.OutputStream os = new java.io.FileOutputStream(out)) {
            if (in == null) return u;
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) os.write(b, 0, n);
        } catch (Throwable e) {
            android.util.Log.w("AIRNavig", "import : copie impossible " + e);
            act.notice("Import : impossible de lire « " + name + " »");
            return u;
        }
        // Vidéo MP4 importée dans une page locale (éditeur vidéo…) : le moteur ne sait pas dessiner
        // ses images sur un canvas (image noire). On la convertit en WebM, que le moteur dessine.
        if (local && type != null && type.startsWith("video/") && !type.contains("webm")
                && (accept.isEmpty() || accept.contains("video/*") || accept.contains("webm") || accept.contains("*/*"))
                && Transcoder.needed(out)) {
            java.io.File webm = new java.io.File(dir, name.replaceAll("\\.[^.]*$", "") + ".webm");
            act.notice("Préparation de la vidéo « " + name + " »…");
            if (Transcoder.run(out, webm, pct -> act.notice("Préparation de la vidéo : " + pct + " %"))) {
                act.notice("Vidéo prête");
                out.delete();
                return Uri.fromFile(webm);
            }
            webm.delete();
            act.notice("Vidéo envoyée telle quelle (conversion impossible)");
        }
        // Photos HEIC/HEIF (appareils Samsung, iPhone…) : le moteur ne sait pas les afficher et les sites
        // non plus, d'où une image noire. Comme Chrome, on envoie une copie JPEG, sauf si le site accepte le HEIC.
        String low = name.toLowerCase(Locale.ROOT);
        boolean heic = (type != null && (type.contains("heic") || type.contains("heif"))) || low.endsWith(".heic") || low.endsWith(".heif");
        if (heic && !accept.contains("heic") && !accept.contains("heif") && android.os.Build.VERSION.SDK_INT >= 28) {
            try {
                android.graphics.Bitmap bmp = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(out),
                        (dec, info, src) -> {
                            // Photo géante : réduite à 4000 px max pour ne pas saturer la mémoire.
                            int w = info.getSize().getWidth(), h = info.getSize().getHeight(), m = Math.max(w, h);
                            if (m > 4000) dec.setTargetSize(w * 4000 / m, h * 4000 / m);
                            dec.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                        });
                java.io.File jpg = new java.io.File(dir, name.replaceAll("(?i)\\.hei[cf]$", "") + ".jpg");
                try (java.io.OutputStream os = new java.io.FileOutputStream(jpg)) {
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, os);
                }
                bmp.recycle();
                out.delete();
                return Uri.fromFile(jpg);
            } catch (Throwable ignored) {
            }
        }
        android.util.Log.i("AIRNavig", "import : " + out.getName() + " " + out.length() + " octets (" + type + ")");
        if (out.length() == 0) act.notice("Import : « " + name + " » est vide");
        return out.length() > 0 ? Uri.fromFile(out) : u;  // copie vide : on garde le lien d'origine
    }

    /** Fenêtres surgissantes : selon le réglage « Fenêtres pop-up ». */
    @Nullable
    @Override
    public GeckoResult<PromptResponse> onPopupPrompt(@NonNull GeckoSession session, @NonNull PopupPrompt prompt) {
        if (act.allowPopups) return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW));
        if (gone()) return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.DENY));
        // Fenêtre ouverte sans que tu cliques : on te demande, site par site.
        String page = act.currentUrl();
        final String origin = Perms.origin(page);
        Boolean d = act.siteDecision(origin + "|popup");
        if (d != null) return GeckoResult.fromValue(prompt.confirm(d ? AllowOrDeny.ALLOW : AllowOrDeny.DENY));
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        String target = prompt.targetUri == null ? "" : prompt.targetUri;
        act.askSite(origin, "ouvrir une fenêtre pop-up" + (target.isEmpty() ? "" : " (" + (target.length() > 80 ? target.substring(0, 80) + "…" : target) + ")"),
                (allow, remember) -> {
                    if (remember) act.rememberSite(origin + "|popup", allow);
                    res.complete(prompt.confirm(allow ? AllowOrDeny.ALLOW : AllowOrDeny.DENY));
                }, () -> res.complete(prompt.confirm(AllowOrDeny.DENY)));
        return res;
    }

    @Nullable
    @Override
    public GeckoResult<PromptResponse> onBeforeUnloadPrompt(@NonNull GeckoSession session, @NonNull BeforeUnloadPrompt prompt) {
        if (gone()) return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW));
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final boolean[] done = {false};
        new AlertDialog.Builder(act)
                .setTitle("Quitter cette page ?")
                .setMessage("Les modifications que tu as faites pourraient ne pas être enregistrées.")
                .setPositiveButton("Quitter", (d, w) -> {
                    done[0] = true;
                    res.complete(prompt.confirm(AllowOrDeny.ALLOW));
                })
                .setNegativeButton("Rester", null)
                .setOnDismissListener(d -> {
                    if (!done[0]) res.complete(prompt.confirm(AllowOrDeny.DENY));
                })
                .show();
        return res;
    }

    @Nullable
    @Override
    public GeckoResult<PromptResponse> onRepostConfirmPrompt(@NonNull GeckoSession session, @NonNull RepostConfirmPrompt prompt) {
        if (gone()) return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.DENY));
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final boolean[] done = {false};
        new AlertDialog.Builder(act)
                .setTitle("Renvoyer le formulaire ?")
                .setMessage("Cette page contient des données déjà envoyées (achat, message…). Les renvoyer peut répéter l'action.")
                .setPositiveButton("Renvoyer", (d, w) -> {
                    done[0] = true;
                    res.complete(prompt.confirm(AllowOrDeny.ALLOW));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(d -> {
                    if (!done[0]) res.complete(prompt.confirm(AllowOrDeny.DENY));
                })
                .show();
        return res;
    }

    /** Authentification HTTP (routeurs, serveurs locaux, intranets) : identifiant + mot de passe. */
    @Nullable
    @Override
    public GeckoResult<PromptResponse> onAuthPrompt(@NonNull GeckoSession session, @NonNull AuthPrompt prompt) {
        if (gone()) return GeckoResult.fromValue(prompt.dismiss());
        final boolean onlyPass = (prompt.authOptions.flags & AuthPrompt.AuthOptions.Flags.ONLY_PASSWORD) != 0;
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final boolean[] done = {false};
        android.widget.LinearLayout box = new android.widget.LinearLayout(act);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int p = act.px(20);
        box.setPadding(p, p / 2, p, 0);
        final EditText user = new EditText(act);
        user.setHint("Identifiant");
        user.setSingleLine(true);
        if (prompt.authOptions.username != null) user.setText(prompt.authOptions.username);
        final EditText pass = new EditText(act);
        pass.setHint("Mot de passe");
        pass.setSingleLine(true);
        pass.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        if (!onlyPass) box.addView(user);
        box.addView(pass);
        String host = prompt.authOptions.uri == null ? null : Uri.parse(prompt.authOptions.uri).getHost();
        String msg = clip(prompt.message);
        if ((prompt.authOptions.flags & AuthPrompt.AuthOptions.Flags.PREVIOUS_FAILED) != 0) msg = "Identifiant ou mot de passe refusé.\n\n" + msg;
        if (prompt.authOptions.uri != null && prompt.authOptions.uri.startsWith("http://") && !Perms.isLocal(Perms.origin(prompt.authOptions.uri)))
            msg = "⚠ Connexion non chiffrée : ton mot de passe peut être lu par d'autres sur le réseau.\n\n" + msg;
        new AlertDialog.Builder(act)
                .setTitle(host == null ? "Connexion demandée" : host + " demande une connexion")
                .setMessage(msg)
                .setView(box)
                .setPositiveButton("Se connecter", (d, w) -> {
                    done[0] = true;
                    res.complete(onlyPass ? prompt.confirm(pass.getText().toString())
                            : prompt.confirm(user.getText().toString(), pass.getText().toString()));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(d -> {
                    if (!done[0]) res.complete(prompt.dismiss());
                })
                .show();
        return res;
    }

    /* ======================= Mots de passe ======================= */

    /** Gecko a détecté un identifiant tapé dans un formulaire : proposer de l'enregistrer. */
    @Nullable
    @Override
    public GeckoResult<PromptResponse> onLoginSave(@NonNull GeckoSession session,
                                                   @NonNull AutocompleteRequest<Autocomplete.LoginSaveOption> request) {
        if (gone() || act.incognito() || request.options.length == 0) return GeckoResult.fromValue(request.dismiss());
        final Autocomplete.LoginSaveOption opt = request.options[0];
        final Autocomplete.LoginEntry e = opt.value;
        final Passwords pw = Passwords.get(act);
        if (pw.isNever(e.origin)) return GeckoResult.fromValue(request.dismiss());
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final boolean[] done = {false};
        boolean update = e.guid != null && !e.guid.isEmpty();
        String host = Uri.parse(e.origin == null ? "" : e.origin).getHost();
        new AlertDialog.Builder(act)
                .setTitle(update ? "Mettre à jour le mot de passe ?" : "Enregistrer le mot de passe ?")
                .setMessage((host == null ? e.origin : host) + (e.username == null || e.username.isEmpty() ? "" : "\nIdentifiant : " + e.username)
                        + "\n\nIl sera chiffré sur ce téléphone.")
                .setPositiveButton(update ? "Mettre à jour" : "Enregistrer", (d, w) -> {
                    done[0] = true;
                    res.complete(request.confirm(opt));
                })
                .setNeutralButton("Jamais pour ce site", (d, w) -> {
                    done[0] = true;
                    pw.setNever(e.origin);
                    res.complete(request.dismiss());
                })
                .setNegativeButton("Pas maintenant", null)
                .setOnDismissListener(d -> {
                    if (!done[0]) res.complete(request.dismiss());
                })
                .show();
        return res;
    }

    /** Plusieurs identifiants pour ce site : choisir lequel remplir. */
    @Nullable
    @Override
    public GeckoResult<PromptResponse> onLoginSelect(@NonNull GeckoSession session,
                                                     @NonNull AutocompleteRequest<Autocomplete.LoginSelectOption> request) {
        if (gone() || request.options.length == 0) return GeckoResult.fromValue(request.dismiss());
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final boolean[] done = {false};
        String[] names = new String[request.options.length];
        for (int i = 0; i < names.length; i++) {
            Autocomplete.LoginEntry e = request.options[i].value;
            names[i] = e.username == null || e.username.isEmpty() ? "(sans identifiant)" : e.username;
        }
        new AlertDialog.Builder(act)
                .setTitle("Se connecter avec")
                .setItems(names, (d, w) -> {
                    done[0] = true;
                    res.complete(request.confirm(request.options[w]));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(d -> {
                    if (!done[0]) res.complete(request.dismiss());
                })
                .show();
        return res;
    }

    /** navigator.share() : partage Android. */
    @Nullable
    @Override
    public GeckoResult<PromptResponse> onSharePrompt(@NonNull GeckoSession session, @NonNull SharePrompt prompt) {
        StringBuilder sb = new StringBuilder();
        if (prompt.text != null) sb.append(prompt.text);
        if (prompt.uri != null) sb.append(sb.length() > 0 ? "\n" : "").append(prompt.uri);
        if (sb.length() == 0) return GeckoResult.fromValue(prompt.confirm(SharePrompt.Result.FAILURE));
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, sb.toString());
        if (prompt.title != null) i.putExtra(Intent.EXTRA_SUBJECT, prompt.title);
        try {
            act.startActivity(Intent.createChooser(i, null));
            return GeckoResult.fromValue(prompt.confirm(SharePrompt.Result.SUCCESS));
        } catch (Exception e) {
            return GeckoResult.fromValue(prompt.confirm(SharePrompt.Result.FAILURE));
        }
    }
}
