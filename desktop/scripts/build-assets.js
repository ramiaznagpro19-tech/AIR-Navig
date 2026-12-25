/* Prépare desktop/gen/ : reprend l'interface commune (assets/air) et l'adapte à Windows.
 * L'interface reste écrite à un seul endroit : toute amélioration faite pour Android profite aussi à l'exe. */
'use strict';
const fs = require('fs');
const path = require('path');
const root = path.join(__dirname, '..', '..');
const src = path.join(root, 'assets', 'air');
const ui = path.join(__dirname, '..', 'ui');
const gen = path.join(__dirname, '..', 'gen');
fs.rmSync(gen, { recursive: true, force: true });
fs.mkdirSync(path.join(gen, 'app'), { recursive: true });
const read = (f) => fs.readFileSync(f, 'utf8');

// Textes propres au téléphone → textes pour Windows.
const TEXTS = {
  'chrome.html': [
    ['<script src="chrome.js"></script>', '<script src="chrome.js"></script>\n<script src="desktop.js"></script>'],
    ['</head>', '<link rel="stylesheet" href="desktop.css">\n</head>'],
    ['Pont Android réservé', 'Pont interne réservé'],
    ['Seuls les certificats officiels du téléphone sont acceptés (pas ceux ajoutés par une appli).', 'Chaque site tourne dans un processus isolé (bac à sable de Chromium).'],
    ['Fichiers locaux coupés par défaut ; une page locale', 'Une page locale'],
    ['Google Safe Browsing actif, contenu mixte bloqué, pages qui plantent isolées.', 'Contenu mixte bloqué, pages qui plantent isolées.'],
    ['APK signé par Rami pour la marque AIR. Empreinte SHA-256 du certificat :', 'Version Windows compilée par GitHub Actions depuis le dépôt AIR-Navig :'],
    ['Appuie longuement sur un onglet puis fais-le glisser', 'Garde le clic appuyé sur un onglet puis fais-le glisser'],
  ],
  'chrome.js': [
    ["set.pos='bottom';saveSet();applySettings('theme')", "set.pos='top';saveSet();applySettings('theme')"],
    ['Suit le téléphone', 'Suit Windows'],
    ['La photo reste sur ton téléphone', 'La photo reste sur ton PC'],
    ['Les langues connues du traducteur de Firefox sont traduites sur le téléphone, sans rien envoyer. Pour les autres, AIR Navig passe par Google Traduction : la page est alors envoyée à Google.', 'Sous Windows, la traduction passe par Google Traduction : l’adresse de la page est envoyée à Google.'],
    ['Les pages sont traduites <b>sur ton téléphone</b> par le moteur Firefox Translations quand il connaît la langue (le modèle, quelques Mo, est téléchargé la première fois). Pour les autres langues, AIR Navig utilise Google Traduction.', 'Sous Windows, les pages sont traduites par Google Traduction : l’adresse de la page traduite est envoyée à Google.'],
    ['Langue du téléphone', 'Langue de Windows'],
  ],
  'home.html': [['Choisis une image dans ton téléphone.', 'Choisis une image sur ton PC.']],
  'blocked.html': [['du reste du téléphone', 'du reste du PC']],
  'error.js': [
    ['Cette adresse est sur ton téléphone ou ton réseau local', 'Cette adresse est sur ton PC ou ton réseau local'],
    ['Sur le téléphone, « localhost » désigne le téléphone lui-même, pas ton ordinateur : utilise l’adresse IP de l’ordinateur sur le Wi-Fi (ex. 192.168.1.20:3000).', '« localhost » désigne ce PC. Pour un autre appareil, utilise son adresse IP (ex. 192.168.1.20:3000).'],
    ['(Wi-Fi ou données mobiles)', '(Wi-Fi ou câble)'],
  ],
};
for (const f of ['chrome.html', 'chrome.js', 'home.html', 'home.js', 'blocked.html', 'blocked.js', 'error.html', 'error.js']) {
  let t = read(path.join(src, f));
  for (const [a, b, optional] of TEXTS[f] || []) {
    if (t.includes(a)) t = t.split(a).join(b);
    else if (!optional) console.warn('::warning::Texte introuvable dans ' + f + ' : ' + a.slice(0, 60));
  }
  fs.writeFileSync(path.join(gen, 'app', f), t);
}
for (const f of ['bridge.js', 'desktop.js', 'desktop.css']) fs.copyFileSync(path.join(ui, f), path.join(gen, 'app', f));

// Script des pages (mode sombre, mode lecture, analyse anti-arnaque) : le même que sur Android, avec un petit adaptateur.
fs.writeFileSync(path.join(gen, 'page-preload.js'),
  "if (/^(https?|file):$/.test(location.protocol)) (function () {\n" +
  read(path.join(ui, 'page-shim.js')) + '\n' +
  ['readerable.js', 'readability.js', 'content.js'].map((f) => read(path.join(src, f))).join('\n;\n') +
  '\n})();\n');
fs.copyFileSync(path.join(root, 'assets', 'blocklist.txt'), path.join(gen, 'blocklist.txt'));
for (const f of ['blocklist-LICENSE.txt', 'readability-LICENSE.txt']) fs.copyFileSync(path.join(root, 'assets', f), path.join(gen, f));
console.log('gen/ prêt');
