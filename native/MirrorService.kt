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
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URLDecoder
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
        const val PORT = 8080

        @Volatile
        var targetShort = 1080

        const val PAGE = """<!DOCTYPE html><html dir="rtl"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Screen</title><style>
html,body{margin:0;height:100%;background:#000;overflow:hidden;font-family:sans-serif;color:#fff}
#v{width:100vw;height:100vh;object-fit:contain;display:block;touch-action:none;user-select:none;-webkit-user-select:none}
#p{position:fixed;left:0;top:50%;transform:translate(-100%,-50%);z-index:8;width:170px;opacity:.6;transition:transform .2s ease,opacity .2s ease}
#p:hover,#p:focus-within,#p.o,#p.k{transform:translate(0,-50%);opacity:1}
#i{display:flex;flex-direction:column;gap:6px;align-items:stretch;max-height:96vh;overflow-y:auto;box-sizing:border-box;background:rgba(20,20,20,.18);padding:8px 10px;border-radius:0 12px 12px 0}
#t{position:absolute;left:100%;top:50%;margin-top:-26px;width:16px;height:52px;background:rgba(61,90,254,.4);border-radius:0 8px 8px 0;color:#fff;font-size:11px;display:flex;align-items:center;justify-content:center;cursor:pointer;user-select:none;-webkit-user-select:none}
#t:before{content:'\25B8'}
#p:hover #t:before,#p:focus-within #t:before,#p.o #t:before,#p.k #t:before{content:'\25C2'}
#p button,#p input{font-size:15px;padding:8px 10px;border-radius:8px;border:0;width:100%;box-sizing:border-box}
#p button{background:rgba(61,90,254,.5);color:#fff;cursor:pointer;text-shadow:0 0 3px #000}
#p input{background:rgba(255,255,255,.55);color:#000}
#s{font-size:13px;color:#ffcc80;text-align:center;text-shadow:0 0 3px #000}
#s:empty{display:none}
.on{background:rgba(46,125,50,.75)!important}
</style></head><body>
<img id="v" src="/stream" alt="">
<div id="p"><div id="i">
<input id="pin" type="tel" placeholder="PIN" maxlength="4">
<button id="bc">تفعيل التحكم</button>
<button id="bb">رجوع</button><button id="bh">الرئيسية</button><button id="br">التطبيقات</button>
<input id="tx" type="text" placeholder="اكتب نص"><button id="bs">إرسال</button><button id="bd">مسح حرف</button>
<button id="bq">الجودة</button>
<button id="bo">الدوران</button>
<button id="bl">اللغة: عربي</button>
<button id="bf">ملء الشاشة</button>
<div id="s"></div>
</div><div id="t"></div></div>
<script>
var v=document.getElementById('v'),P=document.getElementById('p'),S=document.getElementById('s'),ctl=false,g=null,lw=0,lang='ar',qv=@@Q@@;
function q(i){return document.getElementById(i)}
var mt=0;
function msg(t){S.textContent=t||'';if(t){P.classList.add('o');clearTimeout(mt);mt=setTimeout(function(){P.classList.remove('o')},4000)}}
function say(r){if(r==='ok'){msg('');return}msg(r==='badpin'?'رقم الـ PIN غلط':r==='locked'?'محاولات كتير، استنى نص دقيقة':r==='nosvc'?'خدمة التحكم مش مفعلة على الجهاز':'الجهاز ماقدرش ينفذ الأمر')}
function call(a,extra,cb,eb){
fetch('/ctl?k='+encodeURIComponent(q('pin').value)+'&a='+a+(extra||'')).then(function(r){return r.text()}).then(function(t){if(cb){cb(t)}else{say(t)}}).catch(function(){msg('انقطع الاتصال بالجهاز');if(eb){eb()}})}
v.onerror=function(){setTimeout(function(){v.src='/stream?'+Date.now()},1500)};
v.ondragstart=function(){return false};
q('bc').onclick=function(){call('check','',function(t){if(t==='ok'){ctl=true;q('bc').className='on';q('bc').textContent='التحكم شغال';v.style.cursor='crosshair';msg('اكتب من الكيبورد مباشرة (بعد ما تضغط على خانة الكتابة في الجهاز)')}else{ctl=false;q('bc').className='';q('bc').textContent='تفعيل التحكم';v.style.cursor='default';say(t)}})};
q('bb').onclick=function(){call('back')};
q('bh').onclick=function(){call('home')};
q('br').onclick=function(){call('recents')};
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
function mk(e){
var t=(lang==='ar'?KA:KE)[e.code];if(!t)return null;
var s=e.shiftKey;
if(lang==='en'&&/^Key/.test(e.code)&&e.getModifierState&&e.getModifierState('CapsLock')){s=!s}
return t[s?1:0]}
function setLang(l){lang=l;q('bl').textContent=(l==='ar')?'اللغة: عربي':'Language: English';try{localStorage.setItem('lg',l)}catch(x){}}
q('bl').onclick=function(){setLang(lang==='ar'?'en':'ar')};
try{var sl=localStorage.getItem('lg');if(sl==='en'||sl==='ar'){lang=sl}}catch(x){}
setLang(lang);
P.addEventListener('click',function(e){if(e.target.tagName==='BUTTON'){e.target.blur()}});
q('t').onclick=function(){P.classList.toggle('k')};
function setQ(n){qv=n;q('bq').textContent='الجودة: '+n+(n===720?' (أسرع)':' (أوضح)')}
setQ(qv);
q('bq').onclick=function(){var n=(qv===1080)?720:1080;call('q','&v='+n,function(r){if(r==='ok'){setQ(n)}else{say(r)}})};
var rv='@@R@@';
function setR(m){rv=m;q('bo').textContent='الدوران: '+(m==='land'?'أفقي':(m==='port'?'طولي':'تلقائي'))}
setR(rv);
q('bo').onclick=function(){var n=(rv==='auto')?'land':((rv==='land')?'port':'auto');call('rot','&v='+n,function(r){if(r==='ok'){setR(n)}else{say(r)}})};
var kq=[],kb=false;
function kpush(t,val){var l=kq[kq.length-1];if(t==='c'&&l&&l[0]==='c'){l[1]+=val}else{kq.push([t,val])}kpump()}
function kpump(){
if(kb||!kq.length)return;
kb=true;
var it=kq.shift(),a=(it[0]==='c')?'text':it[0],x=(it[0]==='c')?'&v='+encodeURIComponent(it[1]):'';
call(a,x,function(r){kb=false;if(r==='ok'){msg('')}else{kq=[];if(r==='nofield'){msg('مفيش خانة كتابة مفتوحة على الجهاز، اضغط على الخانة الأول')}else if(r==='fail'){msg('الخانة دي ماقبلتش الكتابة، جرب خانة تانية')}else{say(r)}}kpump()},function(){kb=false;kq=[]})}
document.addEventListener('keydown',function(e){
if(!ctl||e.isComposing)return;
var a=document.activeElement;
if(a&&(a.tagName==='INPUT'||a.tagName==='TEXTAREA'))return;
if(e.ctrlKey||e.metaKey||e.altKey)return;
if(e.key==='Backspace'){e.preventDefault();kpush('del','');return}
if(e.key==='Enter'){e.preventDefault();kpush('enter','');return}
var m=mk(e);
if(m!==null){e.preventDefault();kpush('c',m)}});
document.addEventListener('keyup',function(e){
if(ctl&&(e.key===' '||e.key==='Enter')){var a=document.activeElement;if(a&&a.tagName==='BUTTON'){e.preventDefault()}}});
q('tx').onkeydown=function(e){
if(e.key==='Enter'){sendText();return}
if(e.ctrlKey||e.metaKey||e.altKey||e.isComposing)return;
var m=mk(e);if(m===null)return;
e.preventDefault();var t=q('tx');t.setRangeText(m,t.selectionStart,t.selectionEnd,'end')};
q('bf').onclick=function(){var e=document.documentElement;if(e.requestFullscreen){e.requestFullscreen()}};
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
var p=map(e);if(!p)return;
g={t0:Date.now(),pts:[[p[0],p[1],0]],last:0};
try{v.setPointerCapture(e.pointerId)}catch(x){}
e.preventDefault()};
v.onpointermove=function(e){
if(!g)return;
var p=map(e);if(!p)return;
var t=Date.now()-g.t0;
if(t-g.last<40)return;
g.last=t;g.pts.push([p[0],p[1],t])};
v.onpointerup=function(e){
if(!g)return;
var p=map(e),t=Date.now()-g.t0;
if(p){g.pts.push([p[0],p[1],t])}else{var l=g.pts[g.pts.length-1];g.pts.push([l[0],l[1],t])}
var pts=g.pts;g=null;send(pts)};
v.onpointercancel=function(){g=null};
v.oncontextmenu=function(e){if(ctl){e.preventDefault();call('back')}};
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
    private var ht: HandlerThread? = null
    private var handler: Handler? = null
    private var dm: DisplayManager? = null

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
            running = true
        } catch (e: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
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
        // short edge = targetShort (720 fast / 1080 sharp), long edge capped at 2560
        var s = if (shortEdge > targetShort) targetShort.toFloat() / shortEdge else 1f
        if (longEdge * s > 2560f) s = 2560f / longEdge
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

    private var frameBmp: Bitmap? = null

    private fun onImage(r: ImageReader) {
        var img: Image? = null
        try {
            img = r.acquireLatestImage() ?: return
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
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            latest = out.toByteArray()
            frameId++
            if (bmp !== full) bmp.recycle()
        } catch (e: Exception) {
        } finally {
            img?.close()
        }
    }

    private fun startServer() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(PORT))
        server = ss
        thread(isDaemon = true) {
            while (!ss.isClosed) {
                try {
                    val s = ss.accept()
                    thread(isDaemon = true) { handle(s) }
                } catch (e: Exception) {
                    break
                }
            }
        }
    }

    private fun handle(s: Socket) {
        try {
            s.tcpNoDelay = true
            val ins = s.getInputStream().bufferedReader()
            val first = ins.readLine() ?: return
            while (true) {
                val l = ins.readLine() ?: break
                if (l.isEmpty()) break
            }
            val path = first.split(" ").getOrNull(1) ?: "/"
            val os = BufferedOutputStream(s.getOutputStream())
            if (path.startsWith("/stream")) {
                stream(os)
            } else if (path.startsWith("/ctl")) {
                control(os, path)
            } else {
                val body = PAGE.replace("@@Q@@", targetShort.toString()).replace("@@R@@", RemoteControlService.rotMode).toByteArray()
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
            "back", "home", "recents" -> svc.act(a)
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
                targetShort = if ((q["v"]?.toIntOrNull() ?: 1080) <= 720) 720 else 1080
                configure()
                true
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

    private fun stream(os: BufferedOutputStream) {
        clients.incrementAndGet()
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
            clients.decrementAndGet()
        }
    }

    override fun onDestroy() {
        alive = false
        running = false
        try { dm?.unregisterDisplayListener(listener) } catch (e: Exception) {}
        try { server?.close() } catch (e: Exception) {}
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
        super.onDestroy()
    }
}
