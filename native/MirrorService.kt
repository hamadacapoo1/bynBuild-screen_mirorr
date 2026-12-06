package com.example.screen_cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.os.PowerManager
import android.annotation.TargetApi
import android.util.Base64
import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.security.MessageDigest
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URLDecoder
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import java.io.InputStream
import javax.security.auth.x500.X500Principal
import java.security.SecureRandom
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

class MirrorService : Service() {

    companion object {
        @Volatile
        var running = false
        val clients = AtomicInteger(0)

        @Volatile
        var pin = ""

        // بيانات الدخول للسيرفر (يوزر + باسورد) - بتتحمّل من إعدادات التطبيق
        @Volatile
        var authUser = ""

        @Volatile
        var authPass = ""
        const val PORT = 8080        // بيحوّل تلقائيًا لـ HTTPS (مفيش محتوى بيتقدم عليه)
        const val TLS_PORT = 8443    // السيرفر الحقيقي (HTTPS)
        private const val ALIAS = "screencast_tls"

        @Volatile
        var fp = ""

        @Volatile
        var audioOn = false

        // وضع التوافق: HTTP عادي على بورت 8080 (اختياري، للتلفزيونات اللي مبتدعمش HTTPS)
        @Volatile
        var httpMode = false

        // الوضع التفاعلي: أول ما التلفزيون يفتح العنوان يتحول لوضع الكاست (ملء شاشة + صوت + تحكم) من غير PIN
        @Volatile
        var castHome = false

        @Volatile
        var err = ""

        @Volatile
        var targetShort = 720

        @Volatile
        var jpegQuality = 80

        @Volatile
        var maxFps = 24

        @Volatile
        var idleMinutes = 0

        @Volatile
        var inst: MirrorService? = null

        /** 540 = اقتصادي، 720 = متوازن، 1080 = عالي. بيتطبق فورًا حتى والعرض شغال. */
        fun applyPreset(short: Int) {
            when {
                short <= 540 -> { targetShort = 540; jpegQuality = 55; maxFps = 12 }
                short <= 720 -> { targetShort = 720; jpegQuality = 78; maxFps = 24 }
                else -> { targetShort = 1080; jpegQuality = 88; maxFps = 30 }
            }
            inst?.reconfigure()
        }


        /** بيتضاف لآخر الصفحة في وضع الكاست التفاعلي. @@PIN@@ بيتبدل بالـ PIN بعد ما اليوزر والباسورد يتأكدوا. */
        const val CAST_SNIPPET = """<script>
(function(){
q('pin').value='@@PIN@@';
document.body.className='cast';
var ov=document.createElement('div');
ov.style.cssText='position:fixed;left:0;right:0;bottom:0;z-index:30;background:rgba(61,90,254,.85);color:#fff;font-size:26px;text-align:center;padding:16px;cursor:pointer';
ov.textContent='وضع الكاست التفاعلي: اضغط كليك أو أي زر في الكيبورد للبدء (ملء الشاشة + الصوت + التحكم)';
document.body.appendChild(ov);
var started=false;
function go(){
if(started)return;started=true;
var e=document.documentElement;
try{if(e.requestFullscreen){e.requestFullscreen()}else if(e.webkitRequestFullscreen){e.webkitRequestFullscreen()}}catch(x){}
try{if(AC&&!ac){try{ac=new AC({sampleRate:48000})}catch(x){ac=new AC()}}if(ac){ac.resume()}}catch(x){}
call('check','',function(t){
if(t!=='ok'){started=false;ov.textContent=castErr(t)+' (اضغط تاني للمحاولة)';return}
ctl=true;q('bc').className='on';q('bc').textContent='التحكم شغال';v.style.cursor='crosshair';
ov.style.display='none';
if(!aOn){try{q('ba').onclick()}catch(x){}}
try{q('kb').focus()}catch(x){}
},function(){started=false;ov.textContent='انقطع الاتصال بالجهاز (اضغط تاني للمحاولة)'})}
document.addEventListener('mousedown',go,true);
document.addEventListener('keydown',go,true);
document.addEventListener('touchstart',go,true);
ov.onclick=go;
})();
</script>"""

        const val PAGE = """<!DOCTYPE html><html dir="rtl"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Screen</title><style>
html,body{margin:0;height:100%;background:#000;overflow:hidden;font-family:sans-serif;color:#fff}
#v{width:100vw;height:100vh;object-fit:contain;display:block;touch-action:none;user-select:none;-webkit-user-select:none}
#p{position:fixed;left:0;top:50%;transform:translate(-100%,-50%);z-index:8;width:210px;opacity:.6;transition:transform .2s ease,opacity .2s ease}
#p:hover,#p:focus-within,#p.o,#p.k{transform:translate(0,-50%);opacity:1}
#i{display:flex;flex-direction:column;gap:6px;align-items:stretch;max-height:96vh;overflow-y:auto;box-sizing:border-box;background:rgba(20,20,20,.18);padding:10px 12px;border-radius:0 14px 14px 0}
#t{position:absolute;left:100%;top:50%;margin-top:-38px;width:24px;height:76px;background:rgba(61,90,254,.4);border-radius:0 10px 10px 0;color:#fff;font-size:16px;display:flex;align-items:center;justify-content:center;cursor:pointer;user-select:none;-webkit-user-select:none}
#t:before{content:'\25B8'}
#p:hover #t:before,#p:focus-within #t:before,#p.o #t:before,#p.k #t:before{content:'\25C2'}
#p button,#p input{font-size:19px;padding:10px 12px;border-radius:10px;border:0;width:100%;box-sizing:border-box}
#p button{background:rgba(61,90,254,.5);color:#fff;cursor:pointer;text-shadow:0 0 3px #000}
#p input{background:rgba(255,255,255,.55);color:#000}
#s{font-size:17px;color:#ffcc80;text-align:center;text-shadow:0 0 3px #000}
#s:empty{display:none}
.on{background:rgba(46,125,50,.75)!important}
#co{display:none;position:fixed;top:0;left:0;right:0;bottom:0;z-index:20;background:rgba(0,0,0,.85);align-items:center;justify-content:center;flex-direction:column;text-align:center}
#co div{margin:8px;max-width:560px}
#co input,#co button{font-size:22px;padding:12px 18px;margin:6px;border-radius:12px;border:0}
#co button{background:rgba(61,90,254,.8);color:#fff;cursor:pointer}
#cm{color:#ffcc80;min-height:26px}
body.cast #t{opacity:.12}
</style></head><body>
<img id="v" src="/stream" alt="">
<input id="kb" autocomplete="off" autocapitalize="off" spellcheck="false" style="position:fixed;top:0;left:0;width:1px;height:1px;opacity:0;border:0;padding:0;pointer-events:none">
<div id="p"><div id="i">
<input id="pin" type="tel" placeholder="PIN" maxlength="4">
<button id="bk">وضع الكاست</button>
<button id="bc">تفعيل التحكم</button>
<button id="bb">رجوع</button><button id="bh">الرئيسية</button><button id="br">التطبيقات</button><button id="bn">الإشعارات</button><button id="bt">إعدادات سريعة</button>
<input id="tx" type="text" placeholder="اكتب نص"><button id="bs">إرسال</button><button id="bd">مسح حرف</button>
<button id="bq">الجودة</button>
<button id="bsh">لقطة شاشة</button><button id="brec">تسجيل</button><button id="bfl">ملفات الجهاز</button>
<button id="bcs">حافظة التلفزيون←التاب</button><button id="bcg">حافظة التاب←التلفزيون</button>
<button id="bo">الدوران</button>
<button id="bl">اللغة: عربي</button>
<button id="ba">الصوت: مغلق</button>
<button id="bf">ملء الشاشة</button>
<div id="s"></div>
</div><div id="t"></div></div>
<div id="co"><div style="font-size:30px;font-weight:bold">وضع الكاست التفاعلي</div>
<div style="font-size:18px">اكتب الـ PIN الظاهر في التطبيق واضغط ابدأ. هيتفعل: ملء الشاشة + الصوت + التحكم بالكيبورد والماوس.</div>
<div><input id="cp" type="tel" maxlength="4" placeholder="PIN"><button id="cg">ابدأ</button><button id="cx">إلغاء</button></div>
<div id="cm"></div>
<div style="font-size:15px;opacity:.8">الكيبورد: Esc أو F1 = رجوع، F2 = الرئيسية، F3 = التطبيقات، الأسهم وPage Up/Down = تمرير، وباقي الحروف بتتكتب في خانة الكتابة. الماوس: كليك = لمسة، كليك يمين أو ضغط مطول = قايمة الخيارات.</div></div>
<script>
var v=document.getElementById('v'),P=document.getElementById('p'),S=document.getElementById('s'),ctl=false,g=null,lw=0,lang='ar',qv=@@Q@@;
function q(i){return document.getElementById(i)}
var mt=0;
function msg(t){S.textContent=t||'';if(t){P.classList.add('o');clearTimeout(mt);mt=setTimeout(function(){P.classList.remove('o')},4000)}}
function say(r){if(r==='ok'){msg('');return}msg(r==='badpin'?'رقم الـ PIN غلط':r==='locked'?'محاولات كتير، استنى نص دقيقة':r==='nosvc'?'خدمة التحكم مش مفعلة على الجهاز':'الجهاز ماقدرش ينفذ الأمر')}
function call(a,extra,cb,eb){
fetch('/ctl?k='+encodeURIComponent(q('pin').value)+'&a='+a+(extra||''),{credentials:'same-origin'}).then(function(r){return r.text()}).then(function(t){if(cb){cb(t)}else{say(t)}}).catch(function(){msg('انقطع الاتصال بالجهاز');if(eb){eb()}})}
v.onerror=function(){setTimeout(function(){v.src='/stream?'+Date.now()},1500)};
v.ondragstart=function(){return false};
q('bc').onclick=function(){call('check','',function(t){if(t==='ok'){ctl=true;q('bc').className='on';q('bc').textContent='التحكم شغال';try{q('kb').focus()}catch(x){}v.style.cursor='crosshair';msg('اكتب من الكيبورد مباشرة (بعد ما تضغط على خانة الكتابة في الجهاز)')}else{ctl=false;q('bc').className='';q('bc').textContent='تفعيل التحكم';v.style.cursor='default';say(t)}})};
q('bb').onclick=function(){call('back')};
q('bh').onclick=function(){call('home')};
q('br').onclick=function(){call('recents')};
q('bn').onclick=function(){call('notif')};
q('bt').onclick=function(){call('qs')};
q('bd').onclick=function(){call('del')};
function sendText(){var t=q('tx').value;if(!t)return;call('text','&v='+encodeURIComponent(t),function(r){if(r==='ok'){q('tx').value='';msg('')}else{say(r)}})}
q('bs').onclick=sendText;
var KE={},KA={};
(function(){
var n='abcdefghijklmnopqrstuvwxyz',d='1234567890',sh='!@#\u0024%^&*(',i,c;
for(i=0;i<26;i++){c=n.charAt(i);KE['Key'+c.toUpperCase()]=[c,c.toUpperCase()]}
for(i=0;i<10;i++){c=d.charAt(i);KE['Digit'+c]=[c,i===9?')':sh.charAt(i)];KE['Numpad'+c]=[c,c]}
var pe={Minus:['-','_'],Equal:['=','+'],BracketLeft:['[','{'],BracketRight:[']','}'],Backslash:['\\','|'],Semicolon:[';',':'],Quote:["'",'"'],Comma:[',','<'],Period:['.','>'],Slash:['/','?'],Backquote:['`','~'],Space:[' ',' '],NumpadDecimal:['.','.'],NumpadAdd:['+','+'],NumpadSubtract:['-','-'],NumpadMultiply:['*','*'],NumpadDivide:['/','/']};
var k;
for(k in pe){KE[k]=pe[k]}
for(k in KE){KA[k]=KE[k]}
var ar={KeyQ:['ض','\u064E'],KeyW:['ص','\u064B'],KeyE:['ث','\u064F'],KeyR:['ق','\u064C'],KeyT:['ف','لإ'],KeyY:['غ','إ'],KeyU:['ع','`'],KeyI:['ه','÷'],KeyO:['خ','×'],KeyP:['ح','؛'],BracketLeft:['ج','<'],BracketRight:['د','>'],KeyA:['ش','\u0650'],KeyS:['س','\u064D'],KeyD:['ي',']'],KeyF:['ب','['],KeyG:['ل','لأ'],KeyH:['ا','أ'],KeyJ:['ت','ـ'],KeyK:['ن','،'],KeyL:['م','/'],Semicolon:['ك',':'],Quote:['ط','"'],KeyZ:['ئ','~'],KeyX:['ء','\u0652'],KeyC:['ؤ','}'],KeyV:['ر','{'],KeyB:['لا','لآ'],KeyN:['ى','آ'],KeyM:['ة',"'"],Comma:['و',','],Period:['ز','.'],Slash:['ظ','؟'],Backquote:['ذ','\u0651']};
for(k in ar){KA[k]=ar[k]}
})();
var KC={32:'Space',59:'Semicolon',61:'Equal',173:'Minus',186:'Semicolon',187:'Equal',188:'Comma',189:'Minus',190:'Period',191:'Slash',192:'Backquote',219:'BracketLeft',220:'Backslash',221:'BracketRight',222:'Quote',110:'NumpadDecimal',107:'NumpadAdd',109:'NumpadSubtract',106:'NumpadMultiply',111:'NumpadDivide'};
(function(){var i;for(i=65;i<=90;i++){KC[i]='Key'+String.fromCharCode(i)}for(i=48;i<=57;i++){KC[i]='Digit'+String.fromCharCode(i)}for(i=96;i<=105;i++){KC[i]='Numpad'+(i-96)}})();
function kcode(e){var c=e.code;if(!c||c==='Unidentified'){c=KC[e.keyCode]}return c}
function mk(e){
var cd=kcode(e),t=(lang==='ar'?KA:KE)[cd];if(!t)return null;
var s=e.shiftKey;
if(lang==='en'&&/^Key/.test(cd)&&e.getModifierState&&e.getModifierState('CapsLock')){s=!s}
return t[s?1:0]}
function setLang(l){lang=l;q('bl').textContent=(l==='ar')?'اللغة: عربي':'Language: English';try{localStorage.setItem('lg',l)}catch(x){}}
q('bl').onclick=function(){setLang(lang==='ar'?'en':'ar')};
try{var sl=localStorage.getItem('lg');if(sl==='en'||sl==='ar'){lang=sl}}catch(x){}
setLang(lang);
P.addEventListener('click',function(e){if(e.target.tagName==='BUTTON'){e.target.blur()}});
q('t').onclick=function(){P.classList.toggle('k')};
function setQ(n){qv=n;q('bq').textContent='الجودة: '+(n<=540?'اقتصادي':n<=720?'متوازن':'عالي')+' ('+n+')'}
setQ(qv);
q('bq').onclick=function(){var n=(qv<=540)?720:(qv<=720)?1080:540;call('q','&v='+n,function(r){if(r==='ok'){setQ(n)}else{say(r)}})};
var rv='@@R@@';
function setR(m){rv=m;q('bo').textContent='الدوران: '+(m==='land'?'أفقي':(m==='port'?'طولي':'تلقائي'))}
setR(rv);
q('bo').onclick=function(){var n=(rv==='auto')?'land':((rv==='land')?'port':'auto');call('rot','&v='+n,function(r){if(r==='ok'){setR(n)}else{say(r)}})};
var kq=[],kb=false,KN={ArrowUp:'u',ArrowDown:'d',ArrowLeft:'l',ArrowRight:'r',PageUp:'U',PageDown:'D',Home:'h',End:'e'};
function kpush(t,val){if(kq.length>30)return;var l=kq[kq.length-1];if(t==='c'&&l&&l[0]==='c'){l[1]+=val}else{kq.push([t,val])}kpump()}
function kpump(){
if(kb||!kq.length)return;
kb=true;
var it=kq.shift(),a=(it[0]==='c')?'text':it[0],x=(it[0]==='c'||it[0]==='arrow')?'&v='+encodeURIComponent(it[1]):'';
call(a,x,function(r){kb=false;if(r==='ok'){msg('')}else{kq=[];if(r==='nofield'){msg('مفيش خانة كتابة مفتوحة على الجهاز، اضغط على الخانة الأول')}else if(r==='fail'){msg('الخانة دي ماقبلتش الكتابة، جرب خانة تانية')}else{say(r)}}kpump()},function(){kb=false;kq=[]})}
document.addEventListener('keydown',function(e){
if(!ctl||e.isComposing||e.keyCode===229)return;
var a=document.activeElement;
if(a&&(a.tagName==='INPUT'||a.tagName==='TEXTAREA')&&a.id!=='kb')return;
if(e.ctrlKey||e.metaKey||e.altKey)return;
if(e.key==='Backspace'||e.keyCode===8){e.preventDefault();kpush('del','');return}
if(e.key==='Enter'||e.keyCode===13){e.preventDefault();kpush('enter','');return}
if(e.key==='Escape'||e.key==='F1'){e.preventDefault();kpush('back','');return}
if(e.key==='F2'){e.preventDefault();kpush('home','');return}
if(e.key==='F3'){e.preventDefault();kpush('recents','');return}
if(KN[e.key]){e.preventDefault();kpush('arrow',KN[e.key]);return}
var m=mk(e);
if(m!==null){e.preventDefault();kpush('c',m)}});
function kbFlush(){var k=q('kb'),t=k.value;k.value='';if(ctl&&t){kpush('c',t)}}
q('kb').addEventListener('input',function(e){if(e.isComposing)return;kbFlush()});
q('kb').addEventListener('compositionend',function(){kbFlush()});
document.addEventListener('keyup',function(e){
if(ctl&&(e.key===' '||e.key==='Enter')){var a=document.activeElement;if(a&&a.tagName==='BUTTON'){e.preventDefault()}}});
q('tx').onkeydown=function(e){
if(e.key==='Enter'){sendText();return}
if(e.ctrlKey||e.metaKey||e.altKey||e.isComposing)return;
var m=mk(e);if(m===null)return;
e.preventDefault();var t=q('tx');t.setRangeText(m,t.selectionStart,t.selectionEnd,'end')};
q('bf').onclick=function(){var e=document.documentElement;if(e.requestFullscreen){e.requestFullscreen()}};
q('bsh').onclick=function(){var a=document.createElement('a');a.href='/shot';a.download='screen.jpg';document.body.appendChild(a);a.click();document.body.removeChild(a)};
q('bfl').onclick=function(){window.open('/files','_blank')};
q('bcs').onclick=function(){var t=q('tx').value;if(!t){msg('اكتب النص في خانة الكتابة الأول');return}call('clipset','&v='+encodeURIComponent(t),function(r){if(r==='ok'){msg('اتنسخ لحافظة الجهاز')}else{say(r)}})};
q('bcg').onclick=function(){call('clipget','',function(r){if(r.indexOf('ok\n')===0){q('tx').value=r.substring(3);msg('اتنقل نص الحافظة لخانة الكتابة')}else{say(r)}})};
var rec=null,rcv=null,rti=0,chunks=[];
q('brec').onclick=function(){
if(rec){rec.stop();return}
if(!window.MediaRecorder||!HTMLCanvasElement.prototype.captureStream){msg('متصفح التلفزيون مبيدعمش التسجيل، استخدم متصفح الكمبيوتر');return}
var w=v.naturalWidth,h=v.naturalHeight;if(!w){msg('مفيش صورة لسه');return}
rcv=document.createElement('canvas');rcv.width=w;rcv.height=h;var cx=rcv.getContext('2d');
rti=setInterval(function(){try{if(v.naturalWidth&&rcv.width!==v.naturalWidth){rcv.width=v.naturalWidth;rcv.height=v.naturalHeight}cx.drawImage(v,0,0,rcv.width,rcv.height)}catch(e){}},66);
var cs=rcv.captureStream(15);
try{rec=new MediaRecorder(cs,{mimeType:'video/webm'})}catch(e){try{rec=new MediaRecorder(cs)}catch(e2){clearInterval(rti);msg('التسجيل مش مدعوم');return}}
chunks=[];rec.ondataavailable=function(e){if(e.data&&e.data.size){chunks.push(e.data)}};
rec.onstop=function(){clearInterval(rti);var b=new Blob(chunks,{type:'video/webm'});var a=document.createElement('a');a.href=URL.createObjectURL(b);a.download='screen.webm';document.body.appendChild(a);a.click();document.body.removeChild(a);rec=null;q('brec').textContent='تسجيل';q('brec').className=''};
rec.start(1000);q('brec').textContent='إيقاف التسجيل';q('brec').className='on'};
var ac=null,aOn=false,aId=0,nextT=0,pend=new Uint8Array(0),AC=window.AudioContext||window.webkitAudioContext;
function aStop(m){aOn=false;aId++;pend=new Uint8Array(0);q('ba').className='';q('ba').textContent='الصوت: مغلق';if(m){msg(m)}}
function aFeed(u8){
if(pend.length){var m=new Uint8Array(pend.length+u8.length);m.set(pend,0);m.set(u8,pend.length);u8=m;pend=new Uint8Array(0)}
var n=u8.length-(u8.length%4);
if(n<=0){pend=u8;return}
if(n<u8.length){pend=u8.slice(n)}
var s=new Int16Array(u8.buffer.slice(u8.byteOffset,u8.byteOffset+n));
var fr=n/4,b=ac.createBuffer(2,fr,48000),L=b.getChannelData(0),R=b.getChannelData(1),i;
for(i=0;i<fr;i++){L[i]=s[2*i]/32768;R[i]=s[2*i+1]/32768}
var t=ac.currentTime;
if(nextT<t+0.02){nextT=t+0.12}
if(nextT-t>0.6){return}
var src=ac.createBufferSource();src.buffer=b;src.connect(ac.destination);src.start(nextT);nextT+=b.duration}
function aRead(rd,id){rd.read().then(function(x){if(x.done||!aOn||id!==aId){if(id===aId&&aOn){aStop('انقطع الصوت')}return}aFeed(x.value);aRead(rd,id)}).catch(function(){if(id===aId){aStop('انقطع الصوت')}})}
q('ba').onclick=function(){
if(aOn){aStop();return}
if(!AC||!window.fetch){msg('المتصفح ده مش بيدعم تشغيل الصوت');return}
try{if(!ac){try{ac=new AC({sampleRate:48000})}catch(x){ac=new AC()}}ac.resume()}catch(x){msg('المتصفح ده مش بيدعم تشغيل الصوت');return}
var id=++aId;aOn=true;nextT=0;q('ba').className='on';q('ba').textContent='الصوت: شغال';
fetch('/audio',{credentials:'same-origin'}).then(function(r){
if(r.status!==200){aStop('الصوت مش متاح: محتاج أندرويد 10+ وإذن الميكروفون للتطبيق');return}
if(!r.body||!r.body.getReader){aStop('المتصفح ده مش بيدعم بث الصوت');return}
aRead(r.body.getReader(),id)}).catch(function(){aStop('تعذر تشغيل الصوت')})};
function castErr(r){return r==='badpin'?'رقم الـ PIN غلط':r==='locked'?'محاولات كتير، استنى نص دقيقة':r==='nosvc'?'خدمة التحكم مش مفعلة على الجهاز (فعّلها من إمكانية الوصول)':'الجهاز ماقدرش ينفذ الأمر'}
function castOpen(){q('cm').textContent='';q('cp').value=q('pin').value;q('co').style.display='flex';try{q('cp').focus()}catch(x){}}
q('bk').onclick=castOpen;
q('cx').onclick=function(){q('co').style.display='none'};
q('cp').onkeydown=function(e){if(e.key==='Enter'){q('cg').onclick()}};
q('cg').onclick=function(){
var e=document.documentElement;
try{if(e.requestFullscreen){e.requestFullscreen()}else if(e.webkitRequestFullscreen){e.webkitRequestFullscreen()}}catch(x){}
try{if(AC&&!ac){try{ac=new AC({sampleRate:48000})}catch(x){ac=new AC()}}if(ac){ac.resume()}}catch(x){}
q('pin').value=q('cp').value;
call('check','',function(t){
if(t!=='ok'){q('cm').textContent=castErr(t);return}
ctl=true;q('bc').className='on';q('bc').textContent='التحكم شغال';v.style.cursor='crosshair';
document.body.className='cast';
q('co').style.display='none';
P.classList.remove('o');P.classList.remove('k');
if(!aOn){try{q('ba').onclick()}catch(x){}}
try{q('kb').focus()}catch(x){}
},function(){q('cm').textContent='انقطع الاتصال بالجهاز'})};
if(location.hash==='#cast'){castOpen()}
var lt=0,PT='mouse';
function lpCancel(){if(lt){clearTimeout(lt);lt=0}}
var lh=null;
function lpPt(a){return encodeURIComponent(a[0].toFixed(4)+','+a[1].toFixed(4)+',0')}
function lpStart(a){var s={busy:true,pt:null,end:null,last:a};lh=s;call('lps','&p='+lpPt(a),function(r){s.busy=false;if(r!=='ok'){say(r);if(lh===s){lh=null}return}lpFlush(s)},function(){if(lh===s){lh=null}})}
function lpFlush(s){
if(!s||s.busy)return;
if(s.end){var e=s.end;s.end=null;s.busy=true;call('lpe','&p='+lpPt(e),function(){s.busy=false;if(lh===s){lh=null}},function(){s.busy=false;if(lh===s){lh=null}});return}
if(s.pt){var p=s.pt;s.pt=null;s.busy=true;call('lpm','&p='+lpPt(p),function(){s.busy=false;lpFlush(s)},function(){s.busy=false})}}
function lpSend(a){call('lp','&p='+encodeURIComponent(a[0].toFixed(4)+','+a[1].toFixed(4)+',0'))}
function map(e){
var r=v.getBoundingClientRect(),nw=v.naturalWidth,nh=v.naturalHeight;
if(!nw||!nh)return null;
var s=Math.min(r.width/nw,r.height/nh),w=nw*s,h=nh*s,ox=r.left+(r.width-w)/2,oy=r.top+(r.height-h)/2;
var x=(e.clientX-ox)/w,y=(e.clientY-oy)/h;
if(x<0||x>1||y<0||y>1)return null;
return [x,y]}
function send(pts){
if(pts.length>60){var st=Math.ceil(pts.length/60),o=[];for(var i=0;i<pts.length;i+=st){o.push(pts[i])}o.push(pts[pts.length-1]);pts=o}
var s=pts.map(function(a){return a[0].toFixed(4)+','+a[1].toFixed(4)+','+Math.round(a[2])}).join(';');
call('g','&p='+encodeURIComponent(s))}
v.onpointerdown=function(e){
var ae=document.activeElement;if(ae&&P.contains(ae)){ae.blur()}P.classList.remove('k');
if(!ctl)return;
PT=e.pointerType;
if(e.pointerType==='mouse'&&e.button!==0){if(e.button===3){e.preventDefault();call('back')}return}
if(!('ontouchstart' in window)){try{q('kb').focus()}catch(x){}}
var p=map(e);if(!p)return;
g={t0:Date.now(),pts:[[p[0],p[1],0]],last:0,cx:e.clientX,cy:e.clientY,moved:false,lp:false};
lpCancel();
lt=setTimeout(function(){lt=0;if(!g||g.moved)return;g.lp=true;lpStart(g.pts[0])},350);
try{v.setPointerCapture(e.pointerId)}catch(x){}
e.preventDefault()};
v.onpointermove=function(e){
if(!g)return;
if(g.lp){var pq=map(e);if(pq&&lh){lh.last=pq;lh.pt=pq;lpFlush(lh)}return}
if(Math.abs(e.clientX-g.cx)>10||Math.abs(e.clientY-g.cy)>10){g.moved=true;lpCancel()}
var p=map(e);if(!p)return;
var t=Date.now()-g.t0;
if(t-g.last<40)return;
g.last=t;g.pts.push([p[0],p[1],t])};
v.onpointerup=function(e){
lpCancel();
if(!g)return;
if(g.lp){var pe=map(e);g=null;if(lh){lh.end=pe||lh.last;lpFlush(lh)}return}
var p=map(e),t=Date.now()-g.t0;
if(p){g.pts.push([p[0],p[1],t])}else{var l=g.pts[g.pts.length-1];g.pts.push([l[0],l[1],t])}
var pts=g.pts;g=null;send(pts)};
v.onpointercancel=function(){lpCancel();g=null};
v.oncontextmenu=function(e){
if(!ctl)return;
e.preventDefault();
if(PT==='touch'||PT==='pen')return;
var p=map(e);if(!p)return;
lpSend([p[0],p[1],0])};
v.addEventListener('wheel',function(e){
if(!ctl)return;
e.preventDefault();
var n=Date.now();if(n-lw<350)return;lw=n;
var p=map(e);if(!p)return;
var y2=Math.max(0.05,Math.min(0.95,p[1]+(e.deltaY>0?-0.25:0.25)));
send([[p[0],p[1],0],[p[0],y2,220]])},{passive:false});
</script></body></html>"""
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var server: ServerSocket? = null
    private var redirect: ServerSocket? = null
    private var sslCtx: SSLContext? = null
    private var audioRec: AudioRecord? = null
    private val audioClients = CopyOnWriteArrayList<LinkedBlockingQueue<ByteArray>>()
    private var ht: HandlerThread? = null
    private var handler: Handler? = null
    private var dm: DisplayManager? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var latest: ByteArray? = null
    @Volatile private var frameId = 0L
    @Volatile private var alive = true
    private var curW = 0
    private var curH = 0

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) configure()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    private fun readData(i: Intent?): Intent? =
        if (Build.VERSION.SDK_INT >= 33) i?.getParcelableExtra("data", Intent::class.java)
        else i?.getParcelableExtra<Intent>("data")

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startFg()
        if (running) return START_NOT_STICKY
        val data = readData(intent)
        val code = intent?.getIntExtra("code", 0) ?: 0
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val spAuth = getSharedPreferences("auth", Context.MODE_PRIVATE)
        httpMode = spAuth.getBoolean("http", false)
        castHome = spAuth.getBoolean("cast", false)
        applyPreset(spAuth.getInt("preset", 720))
        idleMinutes = spAuth.getInt("idleMin", 0)
        if (authUser.isEmpty() || authPass.isEmpty()) {
            authUser = spAuth.getString("u", "") ?: ""
            authPass = spAuth.getString("p", "") ?: ""
        }
        if (authUser.isEmpty() || authPass.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            alive = true
            pin = (1000 + SecureRandom().nextInt(9000)).toString()
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val p = mpm.getMediaProjection(code, data)
            projection = p
            ht = HandlerThread("mirror").also { it.start() }
            handler = Handler(ht!!.looper)
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSelf()
                }
            }, handler)
            configure()
            dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            dm?.registerDisplayListener(listener, handler)
            startServer()
            startAudio(p)
            acquireLocks()
            running = true
            err = ""
            inst = this
            if (spAuth.getBoolean("dim", false)) setDim(true)
            thread(isDaemon = true) {
                var idleSince = System.currentTimeMillis()
                while (alive) {
                    try { Thread.sleep(10000) } catch (e: Exception) {}
                    val m = idleMinutes
                    if (m <= 0 || clients.get() > 0) {
                        idleSince = System.currentTimeMillis()
                        continue
                    }
                    if (System.currentTimeMillis() - idleSince > m * 60_000L) {
                        stopSelf()
                        break
                    }
                }
            }
        } catch (e: Exception) {
            err = (e.message ?: e.javaClass.simpleName)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Keeps the local Wi-Fi link awake and low-latency while casting (no internet needed). */
    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            val l = wm.createWifiLock(mode, "screencast:wifi")
            l.setReferenceCounted(false)
            l.acquire()
            wifiLock = l
        } catch (e: Exception) {
        }
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val w = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "screencast:cpu")
            w.setReferenceCounted(false)
            w.acquire()
            wakeLock = w
        } catch (e: Exception) {
        }
    }

    private fun startFg() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel("cast", "Screen cast", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "cast") else Notification.Builder(this)
        val n = b.setContentTitle("عرض الشاشة يعمل")
            .setContentText("افتح العنوان في متصفح التلفزيون")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    @Suppress("DEPRECATION")
    private fun realMetrics(): DisplayMetrics {
        val m = DisplayMetrics()
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(m)
        return m
    }

    @Synchronized
    private fun configure() {
        val proj = projection ?: return
        val m = realMetrics()
        val longEdge = max(m.widthPixels, m.heightPixels)
        val shortEdge = min(m.widthPixels, m.heightPixels)
        // short edge = targetShort (720 = matches a 720p TV / 1080 sharper), long edge capped
        var s = if (shortEdge > targetShort) targetShort.toFloat() / shortEdge else 1f
        val cap = if (targetShort <= 720) 1600f else 2560f
        if (longEdge * s > cap) s = cap / longEdge
        val w = (m.widthPixels * s).toInt() and 1.inv()
        val h = (m.heightPixels * s).toInt() and 1.inv()
        if (display != null && w == curW && h == curH) return
        curW = w
        curH = h
        val old = reader
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({ onImage(it) }, handler)
        reader = r
        val d = display
        if (d == null) {
            display = proj.createVirtualDisplay(
                "cast", w, h, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface, null, handler
            )
        } else {
            d.resize(w, h, m.densityDpi)
            d.surface = r.surface
        }
        old?.close()
    }

    fun reconfigure() {
        handler?.post {
            try { configure() } catch (e: Exception) {}
        }
    }

    private var dimView: View? = null

    /** بيخفّض إضاءة شاشة التاب لأقل درجة والعرض شغال (محتاج إذن الظهور فوق التطبيقات، وبعض الأجهزة ممكن تتجاهله). */
    fun setDim(on: Boolean) {
        Handler(Looper.getMainLooper()).post {
            try {
                val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
                if (on) {
                    if (dimView != null) return@post
                    if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) return@post
                    val v = View(this)
                    val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else 2002
                    val lp = WindowManager.LayoutParams(
                        1, 1, type,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT
                    )
                    lp.gravity = Gravity.TOP or Gravity.START
                    lp.screenBrightness = 0.01f
                    wm.addView(v, lp)
                    dimView = v
                } else {
                    dimView?.let { wm.removeView(it) }
                    dimView = null
                }
            } catch (e: Exception) {
            }
        }
    }

    private var lastFrameAt = 0L
    private var frameBmp: Bitmap? = null

    private fun onImage(r: ImageReader) {
        var img: Image? = null
        try {
            img = r.acquireLatestImage() ?: return
            val fps = maxFps
            if (fps in 1..59) {
                val wait = 1000L / fps - (System.currentTimeMillis() - lastFrameAt)
                if (wait in 1..200) Thread.sleep(wait)
            }
            lastFrameAt = System.currentTimeMillis()
            val p = img.planes[0]
            val rowPixels = p.rowStride / p.pixelStride
            var full = frameBmp
            if (full == null || full.width != rowPixels || full.height != img.height) {
                full = Bitmap.createBitmap(rowPixels, img.height, Bitmap.Config.ARGB_8888)
                frameBmp = full
            }
            p.buffer.rewind()
            full!!.copyPixelsFromBuffer(p.buffer)
            val bmp = if (rowPixels != img.width) Bitmap.createBitmap(full, 0, 0, img.width, img.height) else full
            val out = ByteArrayOutputStream(128 * 1024)
            bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
            latest = out.toByteArray()
            frameId++
            if (bmp !== full) bmp.recycle()
        } catch (e: Exception) {
        } finally {
            img?.close()
        }
    }

    /** بيعمل/بيحمّل شهادة HTTPS ذاتية التوقيع، ومفتاحها الخاص محفوظ في Android Keystore (مش بيطلع من الجهاز). */
    @android.annotation.TargetApi(23)
    private fun tlsContext(): SSLContext {
        if (Build.VERSION.SDK_INT < 23) throw IllegalStateException("HTTPS محتاج أندرويد 6 أو أحدث")
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        if (!ks.containsAlias(ALIAS)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY or
                    KeyProperties.PURPOSE_DECRYPT or KeyProperties.PURPOSE_ENCRYPT
            )
                .setKeySize(2048)
                .setDigests(
                    KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA1, KeyProperties.DIGEST_SHA256,
                    KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512
                )
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1)
                .setCertificateSubject(X500Principal("CN=Screen Cast, O=Screen Cast"))
                .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
                .setCertificateNotBefore(Date(System.currentTimeMillis() - 24L * 3600 * 1000))
                .setCertificateNotAfter(Date(System.currentTimeMillis() + 3650L * 24 * 3600 * 1000))
                .build()
            kpg.initialize(spec)
            kpg.generateKeyPair()
        }
        val cert = ks.getCertificate(ALIAS) as X509Certificate
        fp = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            .joinToString(":") { "%02X".format(it) }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, null)
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(kmf.keyManagers, null, null)
        return ctx
    }

    /** التقاط صوت الجهاز (أندرويد 10+ وإذن الميكروفون) وبثه PCM 16-bit ستيريو 48kHz. */
    @TargetApi(29)
    private fun startAudio(p: MediaProjection) {
        audioOn = false
        if (Build.VERSION.SDK_INT < 29) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        try {
            val cfg = AudioPlaybackCaptureConfiguration.Builder(p)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val min = AudioRecord.getMinBufferSize(
                48000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
            )
            val rec = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(cfg)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(maxOf(min, 3840) * 4)
                .build()
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return
            }
            rec.startRecording()
            audioRec = rec
            audioOn = true
            thread(isDaemon = true) {
                val buf = ByteArray(3840) // 20ms
                while (audioOn && alive) {
                    val n = try { rec.read(buf, 0, buf.size) } catch (e: Exception) { -1 }
                    if (n < 0) break
                    if (n == 0) continue
                    val chunk = buf.copyOf(n)
                    for (q in audioClients) {
                        if (!q.offer(chunk)) {
                            q.poll()
                            q.offer(chunk)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            audioOn = false
        }
    }

    private fun audioStream(os: BufferedOutputStream) {
        if (!audioOn) {
            val b = "noaudio".toByteArray()
            os.write(
                ("HTTP/1.1 404 Not Found\r\nContent-Type: text/plain\r\nContent-Length: " + b.size +
                    "\r\nConnection: close\r\n\r\n").toByteArray()
            )
            os.write(b)
            os.flush()
            return
        }
        val q = LinkedBlockingQueue<ByteArray>(25) // ~0.5 ثانية بحد أقصى عشان التأخير ميزيدش
        audioClients.add(q)
        try {
            os.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                    "Cache-Control: no-cache, no-store\r\nConnection: close\r\n\r\n").toByteArray()
            )
            os.flush()
            while (alive && audioOn) {
                val c = q.poll(1, TimeUnit.SECONDS) ?: continue
                os.write(c)
                os.flush()
            }
        } catch (e: Exception) {
        } finally {
            audioClients.remove(q)
        }
    }

    private fun startServer() {
        var ctx: SSLContext? = null
        try {
            ctx = tlsContext()
            sslCtx = ctx
        } catch (e: Exception) {
            // لو وضع HTTP مفعّل نكمّل بيه حتى لو HTTPS فشل، غير كده نوقف عشان منشتغلش من غير تشفير بالغلط
            if (!httpMode) throw e
            fp = ""
        }
        if (ctx != null) {
            val ss = ctx.serverSocketFactory.createServerSocket() as SSLServerSocket
            ss.reuseAddress = true
            val want = listOf("TLSv1.3", "TLSv1.2")
            val have = ss.supportedProtocols.toSet()
            ss.enabledProtocols = want.filter { it in have }.toTypedArray()
            ss.bind(InetSocketAddress(TLS_PORT))
            server = ss
            thread(isDaemon = true) {
                while (!ss.isClosed) {
                    try {
                        val s = ss.accept()
                        thread(isDaemon = true) { handle(s) }
                    } catch (e: Exception) {
                        if (ss.isClosed) break
                        try { Thread.sleep(100) } catch (x: Exception) {}
                    }
                }
            }
        }
        // بورت 8080: افتراضيًا بيحوّل لـ HTTPS من غير ما يقدم محتوى، ولو وضع HTTP مفعّل بيقدم الصفحة نفسها (بنفس اليوزر والباسورد)
        try {
            val rs = ServerSocket()
            rs.reuseAddress = true
            rs.bind(InetSocketAddress(PORT))
            redirect = rs
            thread(isDaemon = true) {
                while (!rs.isClosed) {
                    try {
                        val c = rs.accept()
                        if (httpMode) {
                            thread(isDaemon = true) { handle(c) }
                        } else {
                            thread(isDaemon = true) { redirectToHttps(c) }
                        }
                    } catch (e: Exception) {
                        if (rs.isClosed) break
                        try { Thread.sleep(100) } catch (x: Exception) {}
                    }
                }
            }
        } catch (e: Exception) {
            if (httpMode) throw IllegalStateException("بورت 8080 مشغول أو مرفوض: " + (e.message ?: ""))
        }
    }

    private fun redirectToHttps(c: Socket, src: InputStream? = null) {
        try {
            c.soTimeout = 5000
            val ins = (src ?: c.getInputStream()).bufferedReader()
            ins.readLine() ?: return
            var host = ""
            while (true) {
                val l = ins.readLine() ?: break
                if (l.isEmpty()) break
                if (l.startsWith("host:", ignoreCase = true)) host = l.substring(5).trim().substringBefore(':')
            }
            val ok = host.isNotEmpty() && host.length <= 100 && host.all { it.isLetterOrDigit() || it == '.' || it == '-' }
            val out = c.getOutputStream()
            if (ok) {
                out.write(
                    ("HTTP/1.1 301 Moved Permanently\r\nLocation: https://$host:$TLS_PORT/\r\n" +
                        "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray()
                )
            } else {
                out.write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            }
            out.flush()
        } catch (e: Exception) {
        } finally {
            try { c.close() } catch (e: Exception) {}
        }
    }

    private fun handle(s: Socket) {
        try {
            s.tcpNoDelay = true
            s.soTimeout = 10000
            val ip = Guard.ipOf(s)
            if (Guard.isBanned(ip)) return
            val ins = java.io.BufferedInputStream(s.getInputStream(), 16384)
            val first = readHttpLine(ins) ?: return
            var authHeader: String? = null
            var range: String? = null
            var clen = -1L
            var sc = false
            while (true) {
                val l = readHttpLine(ins) ?: break
                if (l.isEmpty()) break
                val low = l.lowercase()
                if (low.startsWith("authorization:")) {
                    authHeader = l.substring(14).trim()
                } else if (low.startsWith("range:")) {
                    range = l.substring(6).trim()
                } else if (low.startsWith("content-length:")) {
                    clen = l.substring(15).trim().toLongOrNull() ?: -1L
                } else if (low.startsWith("x-sc:")) {
                    sc = true
                }
            }
            val parts = first.split(" ")
            val method = parts.getOrNull(0) ?: "GET"
            val path = parts.getOrNull(1) ?: "/"
            val os = BufferedOutputStream(s.getOutputStream())
            val roMode = path.startsWith("/files") && matchesRo(authHeader)
            if (!roMode) {
                val verdict = checkAuth(authHeader)
                if (verdict != 0) {
                    if (verdict == 2) Guard.fail(ip)
                    denyAuth(os, verdict)
                    return
                }
            }
            Guard.ok(ip)
            s.soTimeout = 0
            if (path.startsWith("/files")) {
                WebFiles.handle(method, path, os, ins, range, clen, sc, roMode)
            } else if (path.startsWith("/shot")) {
                shot(os)
            } else if (path.startsWith("/stream")) {
                stream(os, s)
            } else if (path.startsWith("/audio")) {
                audioStream(os)
            } else if (path.startsWith("/ctl")) {
                control(os, path)
            } else {
                var html = PAGE.replace("@@Q@@", targetShort.toString()).replace("@@R@@", RemoteControlService.rotMode)
                if (castHome || path.startsWith("/cast")) {
                    html = html.replace("</body>", CAST_SNIPPET.replace("@@PIN@@", pin) + "</body>")
                }
                val body = html.toByteArray()
                os.write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " +
                        body.size + "\r\nConnection: close\r\n\r\n").toByteArray()
                )
                os.write(body)
                os.flush()
            }
        } catch (e: Exception) {
        } finally {
            try {
                s.close()
            } catch (e: Exception) {
            }
        }
    }

    private var authFails = 0
    @Volatile private var authLockUntil = 0L

    private fun sameBytes(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    /** 0 = مسموح، 1 = محتاج يوزر وباسورد، 2 = بيانات غلط، 3 = مقفول مؤقتًا */
    @Synchronized
    private fun checkAuth(header: String?): Int {
        val now = System.currentTimeMillis()
        if (now < authLockUntil) return 3
        if (authUser.isEmpty() || authPass.isEmpty()) return 1
        if (header == null || !header.startsWith("Basic ", ignoreCase = true)) return 1
        val decoded = try {
            String(Base64.decode(header.substring(6).trim(), Base64.DEFAULT), Charsets.UTF_8)
        } catch (e: Exception) {
            return 2
        }
        val i = decoded.indexOf(':')
        if (i < 0) return 2
        val u = decoded.substring(0, i)
        val p = decoded.substring(i + 1)
        // نقارن الاتنين دايمًا عشان نتجنب هجمات التوقيت
        val okU = sameBytes(u, authUser)
        val okP = sameBytes(p, authPass)
        if (okU && okP) {
            authFails = 0
            return 0
        }
        authFails++
        if (authFails >= 5) {
            authFails = 0
            authLockUntil = now + 30000L
            return 3
        }
        return 2
    }

    private fun denyAuth(os: BufferedOutputStream, verdict: Int) {
        val locked = verdict == 3
        val text = if (locked) "محاولات كتير، استنى نص دقيقة وجرب تاني" else "لازم تدخل اليوزر والباسورد"
        val body = text.toByteArray(Charsets.UTF_8)
        val head = StringBuilder()
        head.append(if (locked) "HTTP/1.1 429 Too Many Requests\r\n" else "HTTP/1.1 401 Unauthorized\r\n")
        if (!locked) head.append("WWW-Authenticate: Basic realm=\"Screen Cast\", charset=\"UTF-8\"\r\n")
        head.append("Content-Type: text/plain; charset=utf-8\r\nCache-Control: no-store\r\n")
        head.append("Content-Length: ").append(body.size).append("\r\nConnection: close\r\n\r\n")
        os.write(head.toString().toByteArray())
        os.write(body)
        os.flush()
    }

    private var fails = 0
    @Volatile private var lockUntil = 0L

    private fun parseQuery(path: String): Map<String, String> {
        val i = path.indexOf('?')
        if (i < 0) return emptyMap()
        val m = HashMap<String, String>()
        for (kv in path.substring(i + 1).split("&")) {
            val j = kv.indexOf('=')
            if (j <= 0) continue
            try {
                m[kv.substring(0, j)] = URLDecoder.decode(kv.substring(j + 1), "UTF-8")
            } catch (e: Exception) {
            }
        }
        return m
    }

    private fun parsePts(s: String): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        for (part in s.split(";")) {
            val f = part.split(",")
            if (f.size < 3) continue
            val x = f[0].toFloatOrNull()
            val y = f[1].toFloatOrNull()
            val t = f[2].toFloatOrNull()
            if (x != null && y != null && t != null) out.add(floatArrayOf(x, y, t))
            if (out.size >= 120) break
        }
        return out
    }

    @Synchronized
    private fun handleControl(q: Map<String, String>): String {
        val now = System.currentTimeMillis()
        if (now < lockUntil) return "locked"
        if (pin.isEmpty() || q["k"] != pin) {
            fails++
            if (fails >= 5) {
                fails = 0
                lockUntil = now + 30000L
            }
            return "badpin"
        }
        fails = 0
        val svc = RemoteControlService.instance ?: return "nosvc"
        val a = q["a"] ?: ""
        if ((a == "text" || a == "del" || a == "enter") && !svc.hasInput()) return "nofield"
        val ok = when (a) {
            "check" -> true
            "g" -> svc.gesture(parsePts(q["p"] ?: ""))
            "back", "home", "recents", "notif", "qs" -> svc.act(a)
            "lp" -> svc.longPress(parsePts(q["p"] ?: ""))
            "arrow" -> svc.arrowKey(q["v"] ?: "")
            "lps" -> svc.holdStart(parsePts(q["p"] ?: ""))
            "lpm" -> svc.holdMove(parsePts(q["p"] ?: ""))
            "lpe" -> svc.holdEnd(parsePts(q["p"] ?: ""))
            "text" -> svc.typeText(q["v"] ?: "", false)
            "del" -> svc.typeText("", true)
            "enter" -> svc.pressEnter()
            "rot" -> svc.setOrientation(
                when (q["v"]) {
                    "land" -> "land"
                    "port" -> "port"
                    else -> "auto"
                }
            )
            "q" -> {
                applyPreset(q["v"]?.toIntOrNull() ?: 720)
                true
            }
            "clipset" -> svc.setClip(q["v"] ?: "")
            "clipget" -> {
                val t = svc.getClip()
                if (t == null) false else return "ok\n" + t.take(5000)
            }
            else -> false
        }
        return if (ok) "ok" else "fail"
    }

    private fun control(os: BufferedOutputStream, path: String) {
        val body = handleControl(parseQuery(path)).toByteArray()
        os.write(
            ("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nCache-Control: no-store\r\nContent-Length: " +
                body.size + "\r\nConnection: close\r\n\r\n").toByteArray()
        )
        os.write(body)
        os.flush()
    }

    private fun stream(os: BufferedOutputStream, sock: Socket) {
        clients.incrementAndGet()
        val connId = Guard.register("عرض", sock)
        try {
            os.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
                    "Cache-Control: no-cache, no-store\r\nPragma: no-cache\r\nConnection: close\r\n\r\n").toByteArray()
            )
            os.flush()
            var seen = -1L
            var lastSend = 0L
            while (alive) {
                val f = latest
                val id = frameId
                val now = System.currentTimeMillis()
                if (f != null && (id != seen || now - lastSend > 1000)) {
                    seen = id
                    lastSend = now
                    os.write(
                        ("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + f.size + "\r\n\r\n").toByteArray()
                    )
                    os.write(f)
                    os.write("\r\n".toByteArray())
                    os.flush()
                } else {
                    Thread.sleep(25)
                }
            }
        } catch (e: Exception) {
        } finally {
            Guard.unregister(connId)
            clients.decrementAndGet()
        }
    }

    private fun shot(os: BufferedOutputStream) {
        val f = latest
        if (f == null) {
            os.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        } else {
            os.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nCache-Control: no-store\r\n" +
                    "Content-Disposition: attachment; filename=\"screen_" + System.currentTimeMillis() + ".jpg\"\r\n" +
                    "Content-Length: " + f.size + "\r\nConnection: close\r\n\r\n").toByteArray()
            )
            os.write(f)
        }
        os.flush()
    }

    private fun readHttpLine(ins: InputStream): String? {
        val sb = StringBuilder()
        var n = 0
        while (n < 8192) {
            val b = ins.read()
            if (b < 0) return if (n == 0) null else sb.toString()
            if (b == 10) break
            if (b != 13) sb.append(b.toChar())
            n++
        }
        return sb.toString()
    }

    private fun matchesRo(header: String?): Boolean {
        val ru = FtpServer.roUser
        val rp = FtpServer.roPass
        if (ru.isEmpty() || rp.isEmpty() || header == null || !header.startsWith("Basic ", ignoreCase = true)) return false
        val decoded = try {
            String(Base64.decode(header.substring(6).trim(), Base64.DEFAULT), Charsets.UTF_8)
        } catch (e: Exception) {
            return false
        }
        val i = decoded.indexOf(':')
        if (i < 0) return false
        val okU = sameBytes(decoded.substring(0, i), ru)
        val okP = sameBytes(decoded.substring(i + 1), rp)
        return okU && okP
    }

    override fun onDestroy() {
        alive = false
        running = false
        inst = null
        setDim(false)
        audioOn = false
        try { audioRec?.stop() } catch (e: Exception) {}
        try { audioRec?.release() } catch (e: Exception) {}
        audioRec = null
        try { dm?.unregisterDisplayListener(listener) } catch (e: Exception) {}
        try { server?.close() } catch (e: Exception) {}
        try { redirect?.close() } catch (e: Exception) {}
        try { wifiLock?.let { if (it.isHeld) it.release() } } catch (e: Exception) {}
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (e: Exception) {}
        wifiLock = null
        wakeLock = null
        try { display?.release() } catch (e: Exception) {}
        try { reader?.close() } catch (e: Exception) {}
        try { projection?.stop() } catch (e: Exception) {}
        ht?.quitSafely()
        display = null
        reader = null
        projection = null
        latest = null
        frameBmp = null
        clients.set(0)
        pin = ""
        fp = ""
        super.onDestroy()
    }
}
