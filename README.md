# AIR Navig 1.0 — code source

AIR Navig est un navigateur de la marque **AIR**, créé par **Rami**, un peu passionné de développement.

## Contenu
- `java/` : code de l'appli (MainActivity, IncognitoActivity, SandboxActivity, Blocklist, Updater, **Perms** pour GeckoView…)
- `assets/` : interface (chrome.html), pages internes (home, blocked, error)
- `AndroidManifest.xml`, `res/xml/network_security_config.xml`
- La liste de blocage (`assets/blocklist.txt`) vient de https://github.com/StevenBlack/hosts (licence MIT, voir `blocklist-LICENSE.txt`).

## Permissions des sites (GeckoView) — mise à jour importante

Fichier : `java/Perms.java`

- **Par défaut = 0 permission**, y compris pour les sites locaux (`localhost`, `192.168.x.x`, `.local`…).
- Quand un site **demande** une autorisation (micro/vocal, caméra, position, réseau local, DRM…), une boîte de dialogue s’affiche.
- Si l’utilisateur **accepte** → le site reçoit le **maximum** :
  - micro (vocal)
  - caméra
  - géolocalisation
  - accès réseau local
  - DRM
  - autoplay
  - et les autres permissions « max »
- Les choix « toujours » sont mémorisés (sauf en navigation privée).
- L’ouverture des sites (http/https, locaux inclus) doit fonctionner ; les permissions ne bloquent plus par défaut les sites locaux.

## Mises à jour de l'appli
Renseigner `Updater.UPDATE_URL` (adresse HTTPS d'un fichier JSON) :
`{"versionCode": 7, "versionName": "1.4", "url": "https://…/AIR-Navig.apk", "sha256": "…", "notes": "…"}`
L'appli refuse tout APK dont l'empreinte ou la signature diffère de la clé AIR.

## Compiler
Le dépôt contient actuellement un workflow GitHub Actions (WebView + base APK) **et** le fichier `Perms.java` pour la version GeckoView.

Pour la version **GeckoView** complète (celle de l’APK 1.0.28) :
- Utiliser le `build.gradle` + dépendance GeckoView Mozilla.
- Ou reconstruire à partir de l’APK fourni en remplaçant les classes après compilation contre GeckoView.

## Licence
À choisir par Rami (par exemple MIT ou GPL-3.0) avant publication du dépôt.

## Historique (versions WebView)
Voir les sections précédentes pour les thèmes, protections, widget, etc.
