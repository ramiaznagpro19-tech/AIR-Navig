# AIR Navig pour Windows

Même interface qu'AIR Navig sur Android (`assets/air/`), avec un moteur Chromium (Electron) à la place de GeckoView, qui n'existe que pour Android.

- `main.js` : moteur (onglets, bloqueur, HTTPS d'abord, autorisations, bac à sable, test des sites). C'est l'équivalent de `MainActivity.java`.
- `ui/` : ce qui est propre à l'ordinateur (bande d'onglets, boutons de fenêtre, raccourcis clavier).
- `scripts/build-assets.js` : reprend `assets/air/` et adapte les textes. L'interface commune n'est donc écrite qu'une fois.
- `smoke.js` : essais automatiques (`"AIR Navig.exe" --smoke`).

## Compiler
Chaque envoi sur la branche `windows` lance `.github/workflows/windows.yml` : l'exe est fabriqué, installé et essayé sur Windows, puis publié dans « Releases » (étiquette `windows-v1.0.x`).

Sur un PC : `npm ci`, puis `npm start` pour essayer ou `npm run dist` pour fabriquer l'exe.

## Pas encore disponible sous Windows
Gestionnaire de mots de passe, extensions, traduction locale (elle passe par Google Traduction), signature de l'exe.
