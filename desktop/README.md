# AIR Navig pour Windows

Même interface qu'AIR Navig sur Android (`assets/air/`), avec un moteur Chromium (Electron) à la place de GeckoView, qui n'existe que pour Android.

- `main.js` : moteur (onglets, bloqueur, HTTPS d'abord, autorisations, bac à sable, test des sites). C'est l'équivalent de `MainActivity.java`.
- `ui/` : ce qui est propre à l'ordinateur (bande d'onglets, boutons de fenêtre, raccourcis clavier).
- `scripts/build-assets.js` : reprend `assets/air/` et adapte les textes. L'interface commune n'est donc écrite qu'une fois.
- `smoke.js` : essais automatiques (`"AIR Navig.exe" --smoke`).

## Compiler
Chaque envoi sur la branche `windows` lance `.github/workflows/windows.yml` : l'exe est fabriqué, installé et essayé sur Windows, puis publié dans « Releases » (étiquette `windows-v1.0.x`).

Sur un PC : `npm ci`, puis `npm start` pour essayer ou `npm run dist` pour fabriquer l'exe.

## Modules
- `passwords.js` : mots de passe chiffrés par Windows (DPAPI), import et export CSV, Windows Hello avant affichage.
- `extensions.js` : extensions du Chrome Web Store (bibliothèques MIT `electron-chrome-extensions` et `electron-chrome-web-store`).
- `translate.js`, `tr-worker.js` : traduction sur le PC avec Bergamot et les modèles de Firefox Translations (MPL-2.0).
- `updater.js` : cherche les nouvelles versions (au démarrage puis toutes les 6 heures) et, si l'utilisateur accepte, télécharge, vérifie l'empreinte SHA-256 et installe.

## Signer l'exe
Il faut un certificat de signature de code (payant). Ajoute-le dans les secrets du dépôt : `WIN_CSC_LINK` (fichier .pfx en base64) et `WIN_CSC_KEY_PASSWORD`. La compilation signe alors toute seule.
