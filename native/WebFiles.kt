package com.example.screen_cast

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.max
import kotlin.math.min

/** مدير ملفات في المتصفح على نفس سيرفر العرض: تصفح، تحميل، رفع، تشغيل وسائط، مجلد جديد، إعادة تسمية، حذف. */
object WebFiles {
    private val MIME = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif",
        "webp" to "image/webp", "bmp" to "image/bmp",
        "mp4" to "video/mp4", "m4v" to "video/mp4", "webm" to "video/webm", "mkv" to "video/x-matroska",
        "mov" to "video/quicktime", "3gp" to "video/3gpp",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "wav" to "audio/wav",
        "ogg" to "audio/ogg", "opus" to "audio/ogg", "flac" to "audio/flac",
        "pdf" to "application/pdf", "txt" to "text/plain; charset=utf-8", "json" to "application/json",
        "zip" to "application/zip", "apk" to "application/vnd.android.package-archive"
    )
    private val DANGEROUS = setOf("html", "htm", "svg", "xml", "xhtml", "js", "mhtml")

    private fun query(path: String): Map<String, String> {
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

    private fun vpath(arg: String): String {
        val base = if (arg.startsWith("/")) arg else "/$arg"
        val parts = ArrayList<String>()
        for (p in base.split("/")) {
            when (p) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts.add(p)
            }
        }
        return "/" + parts.joinToString("/")
    }

    private fun fileOf(v: String): File = if (v == "/") FtpServer.root else File(FtpServer.root, v.substring(1))

    private fun safe(f: File): Boolean = try {
        val c = f.canonicalPath
        val r = FtpServer.root.canonicalPath
        c == r || c.startsWith("$r/")
    } catch (e: Exception) {
        false
    }

    private fun clean(n: String): String {
        val s = n.replace("/", "").replace("\\", "").filter { it.code >= 32 }.trim()
        return if (s == "." || s == "..") "" else s
    }

    private fun esc(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c.code < 32 -> sb.append(' ')
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    private fun send(os: BufferedOutputStream, code: Int, ctype: String, body: ByteArray, extra: String = "") {
        val reason = when (code) {
            200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"
            411 -> "Length Required"; 416 -> "Range Not Satisfiable"; else -> "Error"
        }
        os.write(
            ("HTTP/1.1 $code $reason\r\nContent-Type: $ctype\r\nCache-Control: no-store\r\nContent-Length: " +
                body.size + "\r\nConnection: close\r\n" + extra + "\r\n").toByteArray()
        )
        os.write(body)
        os.flush()
    }

    private fun json(os: BufferedOutputStream, code: Int, s: String) =
        send(os, code, "application/json; charset=utf-8", s.toByteArray(Charsets.UTF_8))

    private fun err(os: BufferedOutputStream, code: Int, msg: String) =
        json(os, code, "{\"err\":" + esc(msg) + "}")

    private fun del(f: File): Boolean {
        if (!safe(f)) return false
        if (f.isDirectory) {
            for (c in f.listFiles() ?: emptyArray()) del(c)
        }
        return f.delete()
    }

    private fun withIdx(name: String, i: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) + " ($i)" + name.substring(dot) else "$name ($i)"
    }

    fun handle(
        method: String, path: String, os: BufferedOutputStream, ins: InputStream,
        range: String?, clen: Long, hdr: Boolean, roUser: Boolean
    ) {
        val route = path.substringBefore("?").removeSuffix("/")
        if (route == "/files") {
            send(os, 200, "text/html; charset=utf-8", PAGE.toByteArray(Charsets.UTF_8))
            return
        }
        if (!FtpServer.storageOk) {
            err(os, 403, "اسمح للتطبيق بالوصول لكل الملفات من التطبيق الأول")
            return
        }
        val q = query(path)
        val v = vpath(q["p"] ?: "/")
        val f = fileOf(v)
        val canWrite = FtpServer.allowWrite && !roUser
        val isPost = method == "POST" && hdr
        when (route) {
            "/files/api" -> {
                if (!f.isDirectory || !safe(f)) {
                    err(os, 404, "المجلد مش موجود")
                    return
                }
                val items = (f.listFiles() ?: emptyArray())
                    .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
                val sb = StringBuilder("{\"path\":").append(esc(v)).append(",\"w\":").append(canWrite).append(",\"items\":[")
                var first = true
                for (x in items) {
                    if (!first) sb.append(',')
                    first = false
                    sb.append("{\"n\":").append(esc(x.name)).append(",\"d\":").append(x.isDirectory)
                        .append(",\"s\":").append(if (x.isDirectory) 0L else x.length())
                        .append(",\"m\":").append(x.lastModified()).append('}')
                }
                sb.append("]}")
                json(os, 200, sb.toString())
            }
            "/files/get", "/files/dl" -> {
                if (!f.isFile || !safe(f)) {
                    err(os, 404, "الملف مش موجود")
                    return
                }
                serve(os, f, range, route == "/files/dl")
            }
            "/files/up" -> {
                if (!isPost || !canWrite) {
                    err(os, 403, "الرفع غير مسموح")
                    return
                }
                if (clen < 0) {
                    err(os, 411, "حجم الملف مجهول")
                    return
                }
                if (!f.isDirectory || !safe(f)) {
                    err(os, 404, "المجلد مش موجود")
                    return
                }
                val name = clean(q["n"] ?: "")
                if (name.isEmpty()) {
                    err(os, 400, "اسم غير صالح")
                    return
                }
                var target = File(f, name)
                var i = 1
                while (target.exists()) {
                    target = File(f, withIdx(name, i))
                    i++
                }
                val part = File(f, target.name + ".part")
                var ok = false
                try {
                    FileOutputStream(part).use { o ->
                        var left = clen
                        val buf = ByteArray(64 * 1024)
                        while (left > 0) {
                            val n = ins.read(buf, 0, min(buf.size.toLong(), left).toInt())
                            if (n < 0) break
                            o.write(buf, 0, n)
                            left -= n
                        }
                        ok = left == 0L
                    }
                } catch (e: Exception) {
                    ok = false
                }
                if (ok && part.renameTo(target)) {
                    json(os, 200, "{\"ok\":true,\"name\":" + esc(target.name) + "}")
                } else {
                    part.delete()
                    err(os, 400, "فشل الرفع")
                }
            }
            "/files/mk" -> {
                if (!isPost || !canWrite) {
                    err(os, 403, "غير مسموح")
                    return
                }
                val name = clean(q["n"] ?: "")
                val t = File(f, name)
                if (name.isNotEmpty() && f.isDirectory && safe(f) && !t.exists() && t.mkdir()) {
                    json(os, 200, "{\"ok\":true}")
                } else err(os, 400, "تعذر إنشاء المجلد")
            }
            "/files/rm" -> {
                if (!isPost || !canWrite) {
                    err(os, 403, "غير مسموح")
                    return
                }
                if (v != "/" && f.exists() && del(f)) json(os, 200, "{\"ok\":true}") else err(os, 400, "تعذر الحذف")
            }
            "/files/mv" -> {
                if (!isPost || !canWrite) {
                    err(os, 403, "غير مسموح")
                    return
                }
                val name = clean(q["to"] ?: "")
                val parent = f.parentFile
                if (v != "/" && name.isNotEmpty() && f.exists() && safe(f) && parent != null && safe(parent)) {
                    val t = File(parent, name)
                    if (!t.exists() && f.renameTo(t)) {
                        json(os, 200, "{\"ok\":true}")
                        return
                    }
                }
                err(os, 400, "تعذر إعادة التسمية")
            }
            else -> err(os, 404, "غير موجود")
        }
    }

    private fun serve(os: BufferedOutputStream, f: File, range: String?, download: Boolean) {
        val len = f.length()
        val ext = f.name.substringAfterLast('.', "").lowercase()
        val ct = MIME[ext] ?: "application/octet-stream"
        var start = 0L
        var end = len - 1
        var partial = false
        if (range != null && range.startsWith("bytes=", true) && len > 0) {
            val r = range.substring(6).split(",")[0].trim()
            val a = r.substringBefore("-")
            val b = r.substringAfter("-", "")
            if (a.isEmpty()) {
                val n = b.toLongOrNull() ?: 0L
                start = if (n > 0) max(0L, len - n) else -1L
            } else {
                start = a.toLongOrNull() ?: -1L
                if (b.isNotEmpty()) end = min(b.toLongOrNull() ?: end, len - 1)
            }
            if (start < 0 || start > end) {
                send(os, 416, "text/plain", ByteArray(0), "Content-Range: bytes */$len\r\n")
                return
            }
            partial = true
        }
        val disp = if (download || ext in DANGEROUS) "attachment" else "inline"
        val head = StringBuilder()
        head.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        head.append("Content-Type: ").append(ct).append("\r\n")
        head.append("Accept-Ranges: bytes\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n")
        if (ext != "pdf") head.append("Content-Security-Policy: sandbox\r\n")
        head.append("Content-Disposition: ").append(disp).append("; filename*=UTF-8''")
            .append(URLEncoder.encode(f.name, "UTF-8").replace("+", "%20")).append("\r\n")
        if (partial) head.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(len).append("\r\n")
        val n = if (len == 0L) 0L else end - start + 1
        head.append("Content-Length: ").append(n).append("\r\nConnection: close\r\n\r\n")
        os.write(head.toString().toByteArray())
        if (n > 0) {
            RandomAccessFile(f, "r").use { raf ->
                raf.seek(start)
                var left = n
                val buf = ByteArray(64 * 1024)
                while (left > 0) {
                    val r = raf.read(buf, 0, min(buf.size.toLong(), left).toInt())
                    if (r < 0) break
                    os.write(buf, 0, r)
                    left -= r
                }
            }
        }
        os.flush()
    }

    private const val PAGE = """<!DOCTYPE html><html dir="rtl"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>ملفات الجهاز</title><style>
body{margin:0;background:#12141c;color:#fff;font-family:sans-serif;font-size:20px}
#top{position:sticky;top:0;background:#1c2030;padding:10px 14px;z-index:5}
#pth{direction:ltr;display:inline-block;color:#9fb0ff;margin:0 8px;word-break:break-all}
button{font-size:18px;padding:8px 14px;margin:3px;border-radius:10px;border:0;background:#3d5afe;color:#fff;cursor:pointer}
button.s{background:#37405e}button.r{background:#b71c1c}
#st{color:#ffcc80;min-height:24px;margin-top:4px}
.row{display:flex;align-items:center;padding:10px 14px;border-bottom:1px solid #262b3d}
.row:hover{background:#1a1e2c}
.nm{flex:1;cursor:pointer;word-break:break-all}
.sz{color:#8a93b8;font-size:16px;margin:0 10px;white-space:nowrap}
#ov{display:none;position:fixed;top:0;left:0;right:0;bottom:0;background:rgba(0,0,0,.93);z-index:20;flex-direction:column;align-items:center;justify-content:center}
#ov img,#ov video{max-width:96vw;max-height:84vh}
#ov audio{width:80vw}
</style></head><body>
<div id="top"><b>ملفات الجهاز</b><span id="pth"></span><br>
<button id="bu" class="s">⬆ لفوق</button><button id="br" class="s">تحديث</button><button id="bm">📁 مجلد جديد</button><button id="bp">رفع ملفات</button>
<input type="file" id="fi" multiple style="display:none"><div id="st"></div></div>
<div id="ls"></div>
<div id="ov"><div id="oc"></div><button id="ox" class="s">إغلاق</button></div>
<script>
var cur='/',W=false;
function g(i){return document.getElementById(i)}
function st(t){g('st').textContent=t||''}
function sz(n){if(n<1024)return n+' B';if(n<1048576)return (n/1024).toFixed(1)+' KB';if(n<1073741824)return (n/1048576).toFixed(1)+' MB';return (n/1073741824).toFixed(2)+' GB'}
function jn(a,b){return a==='/'?'/'+b:a+'/'+b}
function ext(n){var i=n.lastIndexOf('.');return i<0?'':n.substring(i+1).toLowerCase()}
function kind(n){var e=ext(n);
if('jpg jpeg png gif webp bmp'.split(' ').indexOf(e)>=0)return 'i';
if('mp4 webm mkv mov m4v 3gp'.split(' ').indexOf(e)>=0)return 'v';
if('mp3 m4a aac wav ogg opus flac'.split(' ').indexOf(e)>=0)return 'a';
if(e==='pdf'||e==='txt')return 'o';return ''}
function url(a,p,more){return '/files/'+a+'?p='+encodeURIComponent(p)+(more||'')}
function api(p,cb){var x=new XMLHttpRequest();x.open('GET',url('api',p));
x.onload=function(){var r=null;try{r=JSON.parse(x.responseText)}catch(e){}if(!r){st('خطأ في القراءة');return}cb(r)};
x.onerror=function(){st('انقطع الاتصال بالجهاز')};x.send()}
function post(u,cb,body,prog){var x=new XMLHttpRequest();x.open('POST',u);x.setRequestHeader('X-SC','1');
x.onload=function(){var r={};try{r=JSON.parse(x.responseText)}catch(e){}cb(x.status===200,r)};
x.onerror=function(){cb(false,{err:'انقطع الاتصال'})};
if(prog&&x.upload){x.upload.onprogress=prog}x.send(body||null)}
function load(p){api(p,function(r){if(r.err){st(r.err);return}st('');cur=r.path;W=r.w;g('pth').textContent=cur;
g('bm').style.display=W?'':'none';g('bp').style.display=W?'':'none';
var ls=g('ls');ls.innerHTML='';
if(!r.items.length){var e=document.createElement('div');e.className='row';e.textContent='المجلد فاضي';ls.appendChild(e)}
r.items.forEach(function(it){var row=document.createElement('div');row.className='row';
var nm=document.createElement('div');nm.className='nm';nm.textContent=(it.d?'📁 ':'📄 ')+it.n;
nm.onclick=function(){openIt(it)};row.appendChild(nm);
if(!it.d){var s=document.createElement('span');s.className='sz';s.textContent=sz(it.s);row.appendChild(s);
var d=document.createElement('button');d.className='s';d.textContent='تحميل';
d.onclick=function(){location.href=url('dl',jn(cur,it.n))};row.appendChild(d)}
if(W){var rn=document.createElement('button');rn.className='s';rn.textContent='اسم';
rn.onclick=function(){var n=prompt('الاسم الجديد',it.n);if(n&&n!==it.n){act('mv',jn(cur,it.n),'&to='+encodeURIComponent(n))}};row.appendChild(rn);
var dl=document.createElement('button');dl.className='r';dl.textContent='حذف';
dl.onclick=function(){if(confirm('حذف '+it.n+' ؟')){act('rm',jn(cur,it.n),'')}};row.appendChild(dl)}
ls.appendChild(row)})})}
function act(a,p,more){post(url(a,p,more),function(ok,r){if(ok){load(cur)}else{st(r.err||'فشلت العملية')}})}
function openIt(it){var p=jn(cur,it.n);if(it.d){load(p);return}
var k=kind(it.n),u=url('get',p),oc=g('oc');oc.innerHTML='';
if(k==='i'){var im=document.createElement('img');im.src=u;oc.appendChild(im)}
else if(k==='v'){var vd=document.createElement('video');vd.src=u;vd.controls=true;vd.autoplay=true;oc.appendChild(vd)}
else if(k==='a'){var ad=document.createElement('audio');ad.src=u;ad.controls=true;ad.autoplay=true;oc.appendChild(ad)}
else if(k==='o'){window.open(u,'_blank');return}
else{location.href=url('dl',p);return}
g('ov').style.display='flex'}
g('ox').onclick=function(){g('ov').style.display='none';g('oc').innerHTML=''};
g('bu').onclick=function(){if(cur==='/')return;var i=cur.lastIndexOf('/');load(i<=0?'/':cur.substring(0,i))};
g('br').onclick=function(){load(cur)};
g('bm').onclick=function(){var n=prompt('اسم المجلد الجديد');if(n){act('mk',cur,'&n='+encodeURIComponent(n))}};
g('bp').onclick=function(){g('fi').click()};
g('fi').onchange=function(){var fs=g('fi').files,i=0;
function nxt(){if(i>=fs.length){st('تم رفع '+fs.length+' ملف');g('fi').value='';load(cur);return}
var f=fs[i];st('برفع '+f.name+' ('+(i+1)+'/'+fs.length+')');
post(url('up',cur,'&n='+encodeURIComponent(f.name)),function(ok,r){if(!ok){st(r.err||'فشل الرفع');return}i++;nxt()},f,
function(e){if(e.lengthComputable){st('برفع '+f.name+' '+Math.round(e.loaded*100/e.total)+'%')}})}
if(fs.length){nxt()}};
load('/');
</script></body></html>"""
}
