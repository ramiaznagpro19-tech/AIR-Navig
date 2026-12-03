#!/bin/bash
# Installe AIR Navig sur l'émulateur, l'ouvre, essaie les fonctions et garde captures + journal.
# Chaque commande est limitée dans le temps pour qu'un blocage ne fige pas l'essai.
set -x
mkdir -p out
A() { timeout 60 adb "$@"; }
shot() { sleep 1; timeout 30 adb exec-out screencap -p > "out/$1.png"; }
T() { A shell am start -n app.airnavig/.MainActivity --es airtest "$1"; }
V() { A shell am start -a android.intent.action.VIEW -d "$1" app.airnavig; }
# Touche le bouton dont le texte est $1 (via uiautomator)
tap_text() {
  A shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  A shell cat /sdcard/ui.xml > out/ui.xml
  b=$(grep -io "text=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" out/ui.xml | head -1 | grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]')
  [ -z "$b" ] && { echo "bouton $1 introuvable"; return 1; }
  set -- $(echo "$b" | tr '[],' '   ')
  A shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}
APK=$(ls build/outputs/apk/debug/*.apk | head -1)
timeout 180 adb install -r -g "$APK" > out/install.txt 2>&1
A logcat -c
A shell am start -n app.airnavig/.MainActivity
sleep 35
shot 01-demarrage
# --- Sites et fichiers locaux ---
mkdir -p www
cat > www/index.html <<'HTML'
<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Test local AIR</title><body style="font:18px sans-serif;padding:20px">
<h1>Site local AIR</h1><p id="s">…</p><img src="logo.svg" width="60" alt="image voisine">
<script>
const s=document.getElementById('s');let t='Dictée : '+(window.SpeechRecognition||window.webkitSpeechRecognition?'présente':'absente');
try{const r=new (window.SpeechRecognition||window.webkitSpeechRecognition)();r.lang='fr-FR';t+=' · objet OK ('+typeof r.start+')'}catch(e){t+=' · erreur '+e}
t+=' · caméra : '+(navigator.mediaDevices?'disponible':'absente');s.textContent=t;
setTimeout(()=>navigator.geolocation.getCurrentPosition(p=>{s.textContent+=' · position OK'},e=>{s.textContent+=' · position refusée ('+e.code+')'}),1500);
</script>
HTML
echo '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><circle cx="5" cy="5" r="5" fill="#8b7cff"/></svg>' > www/logo.svg
cat > out/serveur.py <<'PY'
import http.server,functools,sys
class H(http.server.SimpleHTTPRequestHandler):
    def do_POST(self):
        n=int(self.headers.get('Content-Length') or 0);b=self.rfile.read(n)
        msg='RECU %d octets (%s)'%(len(b),self.headers.get('Content-Type','')[:40])
        print('UPLOAD',msg,flush=True)
        self.send_response(200);self.send_header('Content-Type','text/plain; charset=utf-8');self.send_header('Access-Control-Allow-Origin','*');self.end_headers();self.wfile.write(msg.encode())
http.server.ThreadingHTTPServer(('',8080),functools.partial(H,directory='www')).serve_forever()
PY
nohup python3 out/serveur.py > out/serveur.txt 2>&1 &
sleep 2
A reverse tcp:8080 tcp:8080
V "http://localhost:8080/"; sleep 12
shot 00a-site-local-demande
tap_text "Autoriser cette fois" || tap_text "AUTORISER CETTE FOIS"; sleep 4
tap_text "Lorsque vous utilisez l'appli" || tap_text "While using the app" || tap_text "Only this time"; sleep 6
shot 00b-site-local-autorise
A push www/index.html /sdcard/Download/air-test.html
A push www/logo.svg /sdcard/Download/logo.svg
A shell appops set app.airnavig MANAGE_EXTERNAL_STORAGE allow
A shell am start -a android.intent.action.VIEW -d "file:///sdcard/Download/air-test.html" -t text/html app.airnavig; sleep 12
shot 00c-fichier-local
# --- Import / export ---
cat > www/io.html <<'HTML'
<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Import export</title><body style="margin:0;font:18px sans-serif">
<input id="f" type="file" style="display:block;width:100%;height:55vh;background:#335;color:#fff">
<p id="s">…</p><a id="h" href="data.txt" download>http</a>
<script>
const s=document.getElementById('s');
f.onchange=()=>{const x=f.files[0];s.textContent='IMPORT : '+f.files.length+' '+(x&&x.name)+' déclaré='+(x&&x.size)+' type='+(x&&x.type);const r=new FileReader();r.onload=()=>{const b=new Uint8Array(r.result);s.textContent+=' · LU='+b.length+' octets début='+Array.from(b.slice(0,4)).map(v=>v.toString(16)).join(' ');const i=new Image();i.src=URL.createObjectURL(x);i.width=120;document.body.appendChild(i);console.log('AIRTEST '+s.textContent);const fd=new FormData();fd.append('f',x);fetch('/up',{method:'POST',body:fd}).then(q=>q.text()).then(t=>{s.textContent+=' · SERVEUR '+t;console.log('AIRTEST '+s.textContent)}).catch(e=>{s.textContent+=' · ENVOI ERREUR '+e;console.log('AIRTEST '+s.textContent)})};r.onerror=()=>{s.textContent+=' · LECTURE ERREUR '+r.error;console.log('AIRTEST '+s.textContent)};r.readAsArrayBuffer(x)};
setTimeout(()=>{const a=document.createElement('a');a.href=URL.createObjectURL(new Blob(['bonjour'],{type:'text/plain'}));a.download='export-blob.txt';document.body.appendChild(a);a.click();s.textContent='blob lancé'},2000);
setTimeout(()=>{h.click();s.textContent+=' · http lancé'},9000);
</script>
HTML
echo "fichier servi" > www/data.txt
V "http://localhost:8080/io.html"; sleep 6
shot 00d-export-demande
tap_text "Toujours pour ce site" || tap_text "TOUJOURS POUR CE SITE"; sleep 6
shot 00e-export-2
tap_text "Toujours pour ce site" || tap_text "TOUJOURS POUR CE SITE"; sleep 4
A shell ls -l /sdcard/Download/ > out/telechargements.txt 2>&1
python3 - <<'PY'
import zlib,struct
w=h=1400
import os
raw=b''.join(b'\x00'+os.urandom(3*w) for x in range(h))
def ch(t,d):return struct.pack('>I',len(d))+t+d+struct.pack('>I',zlib.crc32(t+d)&0xffffffff)
open('out/photo-test.png','wb').write(b'\x89PNG\r\n\x1a\n'+ch(b'IHDR',struct.pack('>IIBBBBB',w,h,8,2,0,0,0))+ch(b'IDAT',zlib.compress(raw,1))+ch(b'IEND',b''))
PY
ls -l out/photo-test.png
A push out/photo-test.png /sdcard/Download/photo-test.png
A shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/photo-test.png
A shell input tap 160 150; sleep 4
shot 00f-import-demande
tap_text "Autoriser cette fois" || tap_text "AUTORISER CETTE FOIS"; sleep 6
shot 00g-selecteur-android
# Vrai sélecteur d'Android : on choisit la photo comme un utilisateur
if ! tap_text "photo-test.png"; then
  A shell input keyevent KEYCODE_MENU
  A shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; A shell cat /sdcard/ui.xml > out/ui-selecteur.xml
  b=$(grep -o 'content-desc="Show roots"[^>]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' out/ui-selecteur.xml | grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]' | head -1)
  [ -n "$b" ] && { set -- $(echo "$b" | tr '[],' '   '); A shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )); sleep 3; }
  tap_text "Downloads" || tap_text "Téléchargements"; sleep 4
  shot 00h-selecteur-telechargements
  tap_text "photo-test.png"
fi
sleep 12
shot 00i-import-resultat
# Vidéo importée : lecture, image sur canvas 2D et WebGL (éditeurs vidéo)
pip install -q imageio-ffmpeg >/dev/null 2>&1; FF=$(python3 -c "import imageio_ffmpeg;print(imageio_ffmpeg.get_ffmpeg_exe())" 2>/dev/null || echo ffmpeg)
$FF -v error -y -f lavfi -i testsrc=size=640x360:rate=30 -t 6 -c:v libx264 -pix_fmt yuv420p -movflags +faststart www/test.mp4 || echo "pas de ffmpeg"
ls -l www/test.mp4
cat > www/video.html <<'HTML'
<!doctype html><meta name=viewport content="width=device-width"><body style="margin:0;font:14px sans-serif">
<video id=v muted playsinline loop width=300 style="background:#333"></video><canvas id=c width=160 height=90 style="border:1px solid red"></canvas><canvas id=g width=160 height=90 style="border:1px solid blue"></canvas><pre id=o></pre>
<script>
const o=document.getElementById('o'),v=document.getElementById('v');
function L(t){o.textContent+=t+'\n';console.log('AIRTEST VIDEO '+t)}
fetch('test.mp4').then(r=>r.blob()).then(b=>{v.src=URL.createObjectURL(b);v.play().catch(e=>L('play err '+e))});
v.onloadedmetadata=()=>L('meta '+v.videoWidth+'x'+v.videoHeight+' durée='+v.duration.toFixed(2));
v.onerror=()=>L('erreur vidéo '+(v.error&&v.error.code+' '+v.error.message));
setTimeout(()=>{
 L('temps='+v.currentTime.toFixed(2)+' prêt='+v.readyState);
 try{const x=document.getElementById('c').getContext('2d');x.drawImage(v,0,0,160,90);const d=x.getImageData(0,0,160,90).data;let s=0;for(let i=0;i<d.length;i+=4)s+=d[i]+d[i+1]+d[i+2];L('canvas2D somme='+s)}catch(e){L('canvas2D err '+e)}
 try{const gl=document.getElementById('g').getContext('webgl',{preserveDrawingBuffer:true});const t=gl.createTexture();gl.bindTexture(gl.TEXTURE_2D,t);gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,gl.RGBA,gl.UNSIGNED_BYTE,v);const f=gl.createFramebuffer();gl.bindFramebuffer(gl.FRAMEBUFFER,f);gl.framebufferTexture2D(gl.FRAMEBUFFER,gl.COLOR_ATTACHMENT0,gl.TEXTURE_2D,t,0);const p=new Uint8Array(640*360*4);gl.readPixels(0,0,640,360,gl.RGBA,gl.UNSIGNED_BYTE,p);let s=0;for(let i=0;i<p.length;i+=4)s+=p[i]+p[i+1]+p[i+2];L('webgl somme='+s+' err='+gl.getError())}catch(e){L('webgl err '+e)}
 try{const vf=new VideoFrame(v);L('VideoFrame '+vf.codedWidth+' '+vf.format);vf.close()}catch(e){L('VideoFrame err '+e)}
},5000);
</script>
HTML
V "http://localhost:8080/video.html"; sleep 4
tap_text "Autoriser cette fois" || true; sleep 9
shot 00j-video
# Vidéo MP4 (filmée en portrait, avec son) importée dans une page locale : convertie pour le canvas
$FF -v error -y -f lavfi -i testsrc=size=640x360:rate=30 -f lavfi -i sine=frequency=440:sample_rate=44100 -t 6 -c:v libx264 -pix_fmt yuv420p -c:a aac -metadata:s:v:0 rotate=90 -movflags +faststart www/portrait.mp4 || echo "encodage portrait raté"
ls -l www/portrait.mp4
A push www/portrait.mp4 /sdcard/Download/portrait.mp4
sed -e 's#<video id=v#<input type=file id=f accept="video/*" style="font-size:20px"><br><video id=v#' \
    -e "s#fetch('test.mp4').then(r=>r.blob()).then(b=>{v.src=URL.createObjectURL(b);v.play().catch(e=>L('play err '+e))});#document.getElementById('f').onchange=e=>{const b=e.target.files[0];L('fichier '+b.name+' '+b.size+' '+b.type);v.src=URL.createObjectURL(b);v.muted=false;v.play().catch(e=>L('play err '+e));setTimeout(T,5000)};#" \
    -e 's#^setTimeout(()=>{#function T(){L("son="+v.mozHasAudio);#' -e 's#^},5000);#}#' www/video.html > www/video-import.html
V "http://localhost:8080/video-import.html"; sleep 6
T "pick:/sdcard/Download/portrait.mp4"; sleep 2
A shell input tap 60 40; sleep 3
tap_text "Autoriser cette fois" || true; sleep 3
shot 00v-conversion-en-cours
sleep 30
shot 00v-video-convertie
# Même chose sur une page locale file:// avec import du fichier (comme un éditeur vidéo local)
sed -e 's#<video id=v#<input type=file id=f accept="video/*" style="font-size:20px"><br><video id=v#' \
    -e "s#fetch('test.mp4').then(r=>r.blob()).then(b=>{v.src=URL.createObjectURL(b);v.play().catch(e=>L('play err '+e))});#document.getElementById('f').onchange=e=>{const b=e.target.files[0];L('fichier '+b.name+' '+b.size+' '+b.type);v.src=URL.createObjectURL(b);v.play().catch(e=>L('play err '+e));setTimeout(T,5000)};#" \
    -e 's#^setTimeout(()=>{#function T(){#' -e 's#^},5000);#}#' www/video.html > www/video-local.html
A push www/test.mp4 /sdcard/Download/test-video.mp4
A push www/video-local.html /sdcard/Download/video-local.html
V "file:///sdcard/Download/video-local.html"; sleep 5
T "pick:/sdcard/Download/test-video.mp4"; sleep 2
A shell input tap 60 40; sleep 3
tap_text "Autoriser cette fois" || true; sleep 12
shot 00k-video-local
T "sandbox:https://fr.wikipedia.org/wiki/Marseille"; sleep 20
shot 01b-bac-a-sable
A shell input keyevent KEYCODE_BACK; sleep 3
A shell input keyevent KEYCODE_BACK; sleep 3
A shell am start -n app.airnavig/.MainActivity; sleep 3
T "sandbox:https://paypal-verification-compte.invalid/login"; sleep 12
shot 01f-bac-a-sable-introuvable
A shell input keyevent KEYCODE_BACK; sleep 3
A shell am start -n app.airnavig/.MainActivity; sleep 3
T "sandbox:https://testsafebrowsing.appspot.com/s/phishing.html"; sleep 15
shot 01g-bac-a-sable-hameconnage
A shell input keyevent KEYCODE_BACK; sleep 3
A shell am start -n app.airnavig/.MainActivity; sleep 4
V "http://neverssl.com/"; sleep 4
shot 01c-test-en-cours
sleep 14
shot 01d-test-fini
A shell input keyevent KEYCODE_HOME; sleep 70
A shell am start -n app.airnavig/.MainActivity; sleep 8
shot 01e-retour-apres-pause
V "https://fr.wikipedia.org/wiki/Paris"; sleep 30
shot 02-wikipedia
T "show:tabs"; sleep 6
shot 03-onglets
T "collapse"; sleep 2
T "reader"; sleep 12
shot 04-lecture-wikipedia
T "reader"; sleep 8
V "https://developer.mozilla.org/fr/docs/Web/HTML"; sleep 25
T "reader"; sleep 12
shot 05-lecture-mdn
T "reader"; sleep 6
T "show:menu"; sleep 4
shot 06-menu
T "show:trlang"; sleep 3
shot 07-langues
T "collapse"; sleep 2
V "https://de.wikipedia.org/wiki/Berlin"; sleep 30
shot 08-allemand
T "translate:do:fr"; sleep 60
shot 09-traduit-fr
T "translate:do:ja"; sleep 30
shot 10-traduit-japonais
for x in ublock-origin duckduckgo-for-firefox; do
  T "install:https://addons.mozilla.org/firefox/downloads/latest/$x/latest.xpi"; sleep 25
  tap_text "Ajouter" || tap_text "AJOUTER"; sleep 12
  tap_text "Oui"; sleep 2
done
shot 11-extensions-installees
V "https://fr.wikipedia.org/wiki/Lyon"; sleep 20
shot 12-logos-barre
T "tapext:1"; sleep 12
shot 13-fenetre-extension
A shell input keyevent KEYCODE_BACK; sleep 3
A shell input swipe 600 1530 300 1530 300; sleep 2
shot 14-logos-defiles
T "show:addons"; sleep 6
shot 15-extensions
T "show:engines"; sleep 4
shot 16-moteurs
T "collapse"; sleep 2
T "type:localhost:8080"; sleep 8
shot 17-localhost
T "show:set_tr"; sleep 3
shot 18-reglages-traduction
timeout 60 adb logcat -d > out/logcat-complet.txt
grep -E "GeckoConsole|AIRNavig|AndroidRuntime|FATAL|Translations|GeckoView|WebExtension|addon" out/logcat-complet.txt | grep -v "MozAfterPaint\|No impl for message" | tail -3000 > out/logcat-gecko.txt
# ===== Verdict : la mise à jour automatique n'est publiée que si tout ceci passe =====
L=out/logcat-complet.txt; ok=1; : > out/verdict.txt
check() { if grep -qE "$2" "$L"; then echo "OK   $1" >> out/verdict.txt; else echo "ÉCHEC $1" >> out/verdict.txt; ok=0; fi; }
if grep -A3 "FATAL EXCEPTION" "$L" | grep -q "app.airnavig"; then echo "ÉCHEC plantage de l'appli" >> out/verdict.txt; ok=0; else echo "OK   aucun plantage" >> out/verdict.txt; fi
check "import de fichier lu en entier" "AIRTEST IMPORT .*LU=5883253"
check "fichier reçu par le serveur" "SERVEUR RECU 58834"
check "vidéo convertie" "conversion : portrait.webm"
check "image vidéo sur canvas" "canvas2D somme=[1-9]"
check "bac à sable" "bac à sable : fin, réussi=true"
cat out/verdict.txt
[ $ok = 1 ] || { echo "Essai raté"; exit 1; }
exit 0
