import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:qr_flutter/qr_flutter.dart';
import 'config.dart';

void main() => runApp(const App());

/// المميزات الجديدة اللي بتظهر في التطبيق (وفي ملف WHATS_NEW.txt للنسخ على رسالة الـ commit)
const List<String> kWhatsNew = [
  'مدير ملفات في المتصفح (/files): تصفح وتحميل ورفع وتشغيل فيديو وصور وصوت من التاب',
  'جودة العرض: اقتصادي / متوازن / عالي وبتتغير فورًا، مع تحكم في الإطارات',
  'QR Code لعنوان العرض بدل كتابته',
  'مجلد مشاركة محدد ويوزر قراءة فقط لـ FTP والملفات',
  'تشفير FTPS اختياري (AUTH TLS) مع خيار إجبار التشفير',
  'قائمة الأجهزة المتصلة مع طرد وحظر 15 دقيقة، وحظر تلقائي بعد محاولات دخول غلط كتير',
  'إيقاف تلقائي لو مفيش أجهزة متصلة، وتعتيم شاشة التاب أثناء العرض',
  'زر "عرض الشاشة" في لوحة الإعدادات السريعة',
  'لقطة شاشة وتسجيل فيديو من المتصفح، ومزامنة الحافظة بين التلفزيون والتاب',
  'مشاركة ملفات الجهاز عبر FTP: شغّل السيرفر وادخل من الكمبيوتر أو أي جهاز على نفس الشبكة',
  'أيقونة جديدة للبرنامج: شاشة تلفزيون وموجات كاست ومؤشر ماوس، بتناسب فكرة التطبيق',
];

class App extends StatelessWidget {
  const App({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'عرض الشاشة',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        useMaterial3: true,
        colorSchemeSeed: const Color(0xFF3D5AFE),
        brightness: Brightness.dark,
      ),
      builder: (context, child) =>
          Directionality(textDirection: TextDirection.rtl, child: child!),
      home: const Home(),
    );
  }
}

class UpdateInfo {
  final int build;
  final String tag;
  final String notes;
  final String apkUrl;
  final String date;
  final int size;
  UpdateInfo(this.build, this.tag, this.notes, this.apkUrl,
      {this.date = '', this.size = 0});

  /// نفس رقم الإصدار اللي بيتعمله build في GitHub Actions (1.0.<رقم البناء>)
  String get versionName => '1.0.$build';
}

class Home extends StatefulWidget {
  const Home({super.key});

  @override
  State<Home> createState() => _HomeState();
}

class _HomeState extends State<Home> {
  static const ch = MethodChannel('screencast');
  bool running = false;
  bool busy = false;
  int clients = 0;
  int port = 8443;
  String fp = '';
  bool audioOn = false;
  bool httpPref = false;
  bool httpRun = false;
  bool castPref = false;
  List<String> ips = [];
  String err = '';
  String pin = '';
  bool ctlOn = false;
  String? ip;
  Timer? timer;
  int curBuild = 0;
  String curName = '';
  bool checking = false;
  UpdateInfo? update;
  final userCtl = TextEditingController();
  final passCtl = TextEditingController();
  bool hidePass = true;
  bool credsSaved = false;
  bool ftpRun = false;
  bool ftpBusy = false;
  bool ftpWrite = true;
  bool storageOk = false;
  int ftpClients = 0;
  int ftpPort = 2121;
  String ftpErr = '';
  final ftpPortCtl = TextEditingController(text: '2121');
  int preset = 720;
  int idleMin = 0;
  bool dimPref = false;
  String shareRoot = '';
  bool ftpsPref = false;
  bool ftpsReq = false;
  final roUserCtl = TextEditingController();
  final roPassCtl = TextEditingController();
  List<Map<String, dynamic>> conns = [];

  @override
  void initState() {
    super.initState();
    init();
    refresh();
    timer = Timer.periodic(const Duration(seconds: 1), (_) => refresh());
  }

  @override
  void dispose() {
    timer?.cancel();
    userCtl.dispose();
    passCtl.dispose();
    ftpPortCtl.dispose();
    roUserCtl.dispose();
    roPassCtl.dispose();
    super.dispose();
  }

  Future<void> loadCreds() async {
    try {
      final c = await ch.invokeMapMethod<String, dynamic>('getCreds');
      final u = (c?['user'] as String?) ?? '';
      final p = (c?['pass'] as String?) ?? '';
      userCtl.text = u;
      passCtl.text = p;
      credsSaved = u.isNotEmpty && p.length >= 6;
      httpPref = c?['http'] == true;
      castPref = c?['cast'] == true;
      final f = await ch.invokeMapMethod<String, dynamic>('getFtpPrefs');
      ftpWrite = f?['write'] != false;
      ftpPort = (f?['port'] as int?) ?? 2121;
      ftpPortCtl.text = '$ftpPort';
      final st = await ch.invokeMapMethod<String, dynamic>('getSettings');
      preset = (st?['preset'] as int?) ?? 720;
      idleMin = (st?['idleMin'] as int?) ?? 0;
      dimPref = st?['dim'] == true;
      shareRoot = (st?['shareRoot'] as String?) ?? '';
      ftpsPref = st?['ftps'] == true;
      ftpsReq = st?['ftpsReq'] == true;
      roUserCtl.text = (st?['roUser'] as String?) ?? '';
      roPassCtl.text = (st?['roPass'] as String?) ?? '';
    } catch (_) {}
  }

  Future<bool> saveCreds() async {
    final u = userCtl.text.trim();
    final p = passCtl.text;
    if (u.isEmpty) {
      snack('اكتب اسم المستخدم');
      return false;
    }
    if (u.contains(':')) {
      snack('اسم المستخدم مينفعش يحتوي على :');
      return false;
    }
    if (p.length < 6) {
      snack('الباسورد لازم يكون 6 حروف أو أرقام على الأقل');
      return false;
    }
    try {
      await ch.invokeMethod('setCreds', {'user': u, 'pass': p});
      if (mounted) setState(() => credsSaved = true);
      snack('تم حفظ اليوزر والباسورد');
      return true;
    } on PlatformException {
      snack('تعذر حفظ البيانات');
      return false;
    }
  }

  Future<void> init() async {
    await loadCreds();
    try {
      final v = await ch.invokeMapMethod<String, dynamic>('version');
      curBuild = (v?['code'] as int?) ?? 0;
      curName = (v?['name'] as String?) ?? '';
    } catch (_) {}
    if (kRepo.isNotEmpty) {
      try {
        final info = await fetchLatest();
        if (mounted && info != null && info.build > curBuild) {
          setState(() => update = info);
        }
      } catch (_) {}
    }
    if (mounted) setState(() {});
  }

  Future<UpdateInfo?> fetchLatest() async {
    final c = HttpClient()..connectionTimeout = const Duration(seconds: 12);
    try {
      final req = await c.getUrl(
          Uri.parse('https://api.github.com/repos/$kRepo/releases/latest'));
      req.headers.set('Accept', 'application/vnd.github+json');
      req.headers.set('User-Agent', 'screen-cast-app');
      final res = await req.close().timeout(const Duration(seconds: 20));
      if (res.statusCode == 404) return null;
      if (res.statusCode != 200) throw HttpException('HTTP ${res.statusCode}');
      final body = await res.transform(utf8.decoder).join();
      final j = jsonDecode(body) as Map<String, dynamic>;
      final tag = (j['tag_name'] ?? '') as String;
      final m = RegExp(r'(\d+)\s*$').firstMatch(tag);
      final build = int.tryParse(m?.group(1) ?? '') ?? 0;
      String? url;
      var size = 0;
      for (final a in (j['assets'] as List? ?? [])) {
        final n = (a['name'] ?? '') as String;
        if (n.endsWith('.apk')) {
          url = a['browser_download_url'] as String?;
          size = (a['size'] as num?)?.toInt() ?? 0;
          break;
        }
      }
      if (url == null) return null;
      final pub = ((j['published_at'] ?? '') as String);
      final date = pub.length >= 10 ? pub.substring(0, 10) : '';
      return UpdateInfo(build, tag, ((j['body'] ?? '') as String).trim(), url,
          date: date, size: size);
    } finally {
      c.close();
    }
  }

  Future<String> download(String url, void Function(double?) onProgress) async {
    final dir = await ch.invokeMethod<String>('cacheDir');
    final file = File('$dir/update.apk');
    final c = HttpClient()..connectionTimeout = const Duration(seconds: 15);
    IOSink? sink;
    try {
      final req = await c.getUrl(Uri.parse(url));
      req.headers.set('User-Agent', 'screen-cast-app');
      final res = await req.close();
      if (res.statusCode != 200) throw HttpException('HTTP ${res.statusCode}');
      final total = res.contentLength;
      sink = file.openWrite();
      var got = 0;
      await for (final chunk in res) {
        sink.add(chunk);
        got += chunk.length;
        onProgress(total > 0 ? got / total : null);
      }
      await sink.close();
      sink = null;
      return file.path;
    } finally {
      await sink?.close();
      c.close();
    }
  }

  Future<void> onUpdatePressed() async {
    if (checking) return;
    if (kRepo.isEmpty) {
      snack('التحديث مش متظبط. ابني البرنامج من GitHub Actions الأول');
      return;
    }
    setState(() => checking = true);
    UpdateInfo? info;
    try {
      info = await fetchLatest();
    } catch (_) {
      if (mounted) setState(() => checking = false);
      snack('تعذر التحقق من التحديث. اتأكد من الإنترنت وحاول تاني');
      return;
    }
    if (!mounted) return;
    final newer = info != null && info.build > curBuild;
    setState(() {
      checking = false;
      update = newer ? info : null;
    });
    if (!newer) {
      snack(info == null ? 'مفيش تحديثات منشورة لسه' : 'أنت على آخر إصدار');
      return;
    }
    showUpdateDialog(info!);
  }

  Widget infoRow(IconData icon, String label, String value) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 3),
      child: Row(children: [
        Icon(icon, size: 18, color: Colors.white70),
        const SizedBox(width: 8),
        Text('$label: '),
        Flexible(
          child: Text(value,
              textDirection: TextDirection.ltr,
              style: const TextStyle(fontWeight: FontWeight.bold)),
        ),
      ]),
    );
  }

  void showUpdateDialog(UpdateInfo u) {
    // كل سطر في وصف الإصدار (رسالة الـ commit) بيتعرض كميزة منفصلة
    final feats = u.notes
        .split(RegExp(r'\r?\n'))
        .map((l) => l.trim().replaceFirst(RegExp(r'^([-*•]+|\d+[.)])\s*'), ''))
        .where((l) => l.isNotEmpty)
        .toList();
    final mb = u.size > 0 ? '${(u.size / 1048576).toStringAsFixed(1)} MB' : '';
    showDialog(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Row(children: const [
          Icon(Icons.system_update),
          SizedBox(width: 10),
          Expanded(child: Text('تحديث جديد متاح')),
        ]),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Container(
                width: double.infinity,
                padding: const EdgeInsets.all(12),
                decoration: BoxDecoration(
                  color: Colors.black26,
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    infoRow(Icons.new_releases_outlined, 'الإصدار الجديد',
                        u.versionName),
                    if (curName.isNotEmpty)
                      infoRow(Icons.phone_android, 'إصدارك الحالي', curName),
                    if (u.date.isNotEmpty)
                      infoRow(Icons.event, 'تاريخ الإصدار', u.date),
                    if (mb.isNotEmpty)
                      infoRow(Icons.download, 'حجم التحديث', mb),
                  ],
                ),
              ),
              const SizedBox(height: 14),
              const Text('المميزات الجديدة',
                  style: TextStyle(fontSize: 16, fontWeight: FontWeight.bold)),
              const SizedBox(height: 6),
              if (feats.isEmpty)
                Text('مفيش تفاصيل منشورة للإصدار ده.',
                    style: TextStyle(color: Colors.white.withAlpha(150)))
              else
                for (final f in feats)
                  Padding(
                    padding: const EdgeInsets.symmetric(vertical: 3),
                    child: Row(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        const Padding(
                          padding: EdgeInsets.only(top: 2),
                          child: Icon(Icons.check_circle,
                              size: 16, color: Colors.greenAccent),
                        ),
                        const SizedBox(width: 8),
                        Expanded(child: Text(f)),
                      ],
                    ),
                  ),
            ],
          ),
        ),
        actions: [
          TextButton(
              onPressed: () => Navigator.pop(ctx),
              child: const Text('إلغاء')),
          FilledButton(
            onPressed: () {
              Navigator.pop(ctx);
              doInstall(u);
            },
            child: const Text('تحديث الآن'),
          ),
        ],
      ),
    );
  }

  Future<void> doInstall(UpdateInfo u) async {
    final prog = ValueNotifier<double?>(null);
    showDialog(
      context: context,
      barrierDismissible: false,
      builder: (_) => AlertDialog(
        title: const Text('جاري تنزيل التحديث'),
        content: ValueListenableBuilder<double?>(
          valueListenable: prog,
          builder: (_, v, __) => Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              LinearProgressIndicator(value: v),
              const SizedBox(height: 10),
              Text(v == null ? '...' : '${(v * 100).toStringAsFixed(0)}%'),
            ],
          ),
        ),
      ),
    );
    String? path;
    try {
      path = await download(u.apkUrl, (v) => prog.value = v);
    } catch (_) {
      path = null;
    }
    if (mounted) Navigator.of(context, rootNavigator: true).pop();
    if (path == null) {
      snack('فشل تنزيل التحديث. حاول تاني');
      return;
    }
    try {
      final r = await ch.invokeMethod<String>('install', {'path': path});
      if (r == 'permission') {
        snack('فعّل "السماح بالتثبيت من هذا المصدر" ثم اضغط تحديث تاني');
      }
    } on PlatformException catch (e) {
      snack('تعذر التثبيت: ${e.message}');
    }
  }

  Future<void> openAccessibility() async {
    try {
      await ch.invokeMethod('openAccessibility');
    } catch (_) {
      snack('مقدرتش أفتح إعدادات إمكانية الوصول');
    }
  }

  Future<void> openAppInfo() async {
    try {
      await ch.invokeMethod('openAppInfo');
    } catch (_) {
      snack('مقدرتش أفتح معلومات التطبيق');
    }
  }

  void snack(String t) {
    if (!mounted) return;
    ScaffoldMessenger.of(context)
        .showSnackBar(SnackBar(content: Text(t)));
  }

  Future<void> refresh() async {
    try {
      final m = await ch.invokeMapMethod<String, dynamic>('status');
      if (m == null || !mounted) return;
      setState(() {
        running = m['running'] == true;
        clients = (m['clients'] as int?) ?? 0;
        ip = m['ip'] as String?;
        port = (m['port'] as int?) ?? 8443;
        fp = (m['fp'] as String?) ?? '';
        audioOn = m['audio'] == true;
        httpRun = m['http'] == true;
        castPref = m['cast'] == true;
        ips = ((m['ips'] as List?) ?? []).map((e) => '$e').toList();
        err = (m['err'] as String?) ?? '';
        pin = (m['pin'] as String?) ?? '';
        ctlOn = m['control'] == true;
        ftpRun = m['ftp'] == true;
        ftpClients = (m['ftpClients'] as int?) ?? 0;
        ftpErr = (m['ftpErr'] as String?) ?? '';
        storageOk = m['storage'] == true;
        conns = ((m['conns'] as List?) ?? [])
            .map((e) => Map<String, dynamic>.from(e as Map))
            .toList();
        if (ftpRun) ftpPort = (m['ftpPort'] as int?) ?? ftpPort;
      });
    } catch (_) {}
  }

  Future<void> start() async {
    if (ip == null) {
      snack('مش متصل بواي فاي. اتصل بشبكة أو شغّل الهوت سبوت الأول');
      return;
    }
    if (!await saveCreds()) return;
    setState(() => busy = true);
    try {
      final ok = await ch.invokeMethod<bool>('start');
      if (ok != true) snack('لازم توافق على صلاحية تسجيل الشاشة');
    } on PlatformException catch (e) {
      snack('حصل خطأ: ${e.message}');
    }
    await Future.delayed(const Duration(milliseconds: 700));
    await refresh();
    if (!running) {
      snack(err.isNotEmpty
          ? 'الخدمة ماشتغلتش: $err'
          : 'الخدمة ماشتغلتش. وافق على تسجيل الشاشة واتأكد إن التطبيق مش مقيّد من توفير البطارية، وجرب تاني');
    }
    if (mounted) setState(() => busy = false);
  }

  Future<void> stop() async {
    try {
      await ch.invokeMethod('stop');
    } catch (_) {}
    await Future.delayed(const Duration(milliseconds: 300));
    await refresh();
  }

  Future<void> openCast() async {
    try {
      final ok = await ch.invokeMethod<bool>('openCast');
      if (ok != true) snack('مقدرتش أفتح إعدادات الكاست على الجهاز ده');
    } catch (_) {
      snack('مقدرتش أفتح إعدادات الكاست على الجهاز ده');
    }
  }

  Future<void> startFtp() async {
    if (ip == null) {
      snack('مش متصل بواي فاي. اتصل بشبكة أو شغّل الهوت سبوت الأول');
      return;
    }
    final port = int.tryParse(ftpPortCtl.text.trim()) ?? 0;
    if (port < 1024 || port > 65535) {
      snack('البورت لازم يكون بين 1024 و 65535');
      return;
    }
    if (!await saveCreds()) return;
    setState(() => ftpBusy = true);
    try {
      await ch.invokeMethod('setFtpPort', {'port': port});
      final r = await ch.invokeMethod<String>('ftpStart');
      if (r == 'perm') {
        snack('اسمح للتطبيق بالوصول لكل الملفات، وبعدين اضغط تشغيل تاني');
      } else if (r == 'creds') {
        snack('اكتب اليوزر والباسورد الأول');
      } else if (r != 'ok') {
        snack('حصل خطأ: ${r ?? ''}');
      }
    } on PlatformException catch (e) {
      snack('حصل خطأ: ${e.message}');
    }
    await Future.delayed(const Duration(milliseconds: 700));
    await refresh();
    if (!ftpRun && ftpErr.isNotEmpty) {
      snack('الـ FTP ماشتغلش: $ftpErr');
    }
    if (mounted) setState(() => ftpBusy = false);
  }

  Future<void> stopFtp() async {
    try {
      await ch.invokeMethod('ftpStop');
    } catch (_) {}
    await Future.delayed(const Duration(milliseconds: 300));
    await refresh();
  }

  Future<void> openStorageAccess() async {
    try {
      await ch.invokeMethod('openStorageAccess');
    } catch (_) {
      snack('مقدرتش أفتح إعدادات الملفات');
    }
  }

  Future<void> setPref(String k, dynamic v) async {
    try {
      final r = await ch.invokeMethod<String>('setSetting', {'k': k, 'v': v});
      if (r == 'perm') {
        snack('اسمح للتطبيق بالظهور فوق التطبيقات الأخرى، وبعدين شغّل الخيار تاني');
        if (k == 'dim' && mounted) setState(() => dimPref = false);
      }
    } on PlatformException {
      snack('تعذر حفظ الإعداد');
    }
  }

  Future<void> saveRo() async {
    final u = roUserCtl.text.trim();
    final p = roPassCtl.text;
    if (u.isEmpty && p.isEmpty) {
      try {
        await ch.invokeMethod('setRo', {'user': '', 'pass': ''});
      } catch (_) {}
      snack('اتلغى يوزر القراءة فقط');
      return;
    }
    if (u.isEmpty || u.contains(':') || p.length < 6) {
      snack('يوزر القراءة: اسم صحيح وباسورد 6 على الأقل');
      return;
    }
    if (u == userCtl.text.trim()) {
      snack('لازم يكون مختلف عن اليوزر الأساسي');
      return;
    }
    try {
      await ch.invokeMethod('setRo', {'user': u, 'pass': p});
      snack('تم حفظ يوزر القراءة فقط');
    } on PlatformException {
      snack('تعذر الحفظ');
    }
  }

  Future<void> kick(int id, bool ban) async {
    try {
      await ch.invokeMethod('kick', {'id': id, 'ban': ban});
    } catch (_) {}
    await refresh();
  }

  Future<void> clearBans() async {
    try {
      await ch.invokeMethod('clearBans');
    } catch (_) {}
    snack('اتلغى كل الحظر');
  }

  Future<void> pickShareFolder() async {
    if (!storageOk) {
      snack('اسمح للتطبيق بالوصول لكل الملفات الأول');
      return;
    }
    String path = shareRoot;
    String top = '';
    String parent = '';
    List<String> dirs = [];
    bool started = false;
    final res = await showDialog<String>(
      context: context,
      builder: (ctx) => StatefulBuilder(builder: (ctx, setS) {
        Future<void> load(String p) async {
          try {
            final m = await ch
                .invokeMapMethod<String, dynamic>('listDirs', {'path': p});
            if (m == null) return;
            setS(() {
              path = m['path'] as String;
              top = m['top'] as String;
              parent = (m['parent'] as String?) ?? '';
              dirs = ((m['dirs'] as List?) ?? []).map((e) => '$e').toList();
            });
          } catch (_) {}
        }

        if (!started) {
          started = true;
          load(path);
        }
        return AlertDialog(
          title: const Text('اختار مجلد المشاركة'),
          content: SizedBox(
            width: double.maxFinite,
            height: 360,
            child: Column(children: [
              Text(path,
                  textDirection: TextDirection.ltr,
                  style: const TextStyle(fontSize: 12)),
              const Divider(),
              Expanded(
                child: ListView(children: [
                  if (path != top && parent.isNotEmpty)
                    ListTile(
                      dense: true,
                      leading: const Icon(Icons.arrow_upward),
                      title: const Text('لفوق'),
                      onTap: () => load(parent),
                    ),
                  for (final d in dirs)
                    ListTile(
                      dense: true,
                      leading: const Icon(Icons.folder_outlined),
                      title: Text(d, textDirection: TextDirection.ltr),
                      onTap: () => load('$path/$d'),
                    ),
                ]),
              ),
            ]),
          ),
          actions: [
            TextButton(
                onPressed: () => Navigator.pop(ctx),
                child: const Text('إلغاء')),
            TextButton(
                onPressed: () => Navigator.pop(ctx, ''),
                child: const Text('كل الذاكرة')),
            FilledButton(
                onPressed: () => Navigator.pop(ctx, path),
                child: const Text('اختيار هذا المجلد')),
          ],
        );
      }),
    );
    if (res == null) return;
    await setPref('shareRoot', res);
    if (mounted) setState(() => shareRoot = res);
  }

  String since(dynamic ms) {
    final t = DateTime.fromMillisecondsSinceEpoch((ms as num).toInt());
    final d = DateTime.now().difference(t);
    if (d.inMinutes < 1) return 'أقل من دقيقة';
    if (d.inHours < 1) return '${d.inMinutes} دقيقة';
    return '${d.inHours} ساعة';
  }

  Widget section(IconData icon, String title, Widget child) {
    return Card(
      margin: const EdgeInsets.only(bottom: 16),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(children: [
              Icon(icon, size: 28),
              const SizedBox(width: 12),
              Expanded(
                child: Text(title,
                    style: const TextStyle(
                        fontSize: 17, fontWeight: FontWeight.bold)),
              ),
            ]),
            const SizedBox(height: 12),
            child,
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final url = ip == null
        ? null
        : (httpRun ? 'http://$ip:8080' : 'https://$ip:$port');
    final castUrl = url == null ? null : '$url/cast';
    final otherIps = ips.where((e) => e != ip).toList();

    final Widget browserBody = running
        ? Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              const Text('افتح متصفح التلفزيون واكتب العنوان ده:'),
              const SizedBox(height: 10),
              Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                decoration: BoxDecoration(
                  color: Colors.black26,
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Row(children: [
                  Expanded(
                    child: SelectableText(
                      url ?? '',
                      textDirection: TextDirection.ltr,
                      style: const TextStyle(
                          fontSize: 22, fontWeight: FontWeight.bold),
                    ),
                  ),
                  IconButton(
                    icon: const Icon(Icons.copy),
                    onPressed: url == null
                        ? null
                        : () {
                            Clipboard.setData(ClipboardData(text: url));
                            snack('تم نسخ العنوان');
                          },
                  ),
                ]),
              ),
              const SizedBox(height: 8),
              const Text('وضع الكاست التفاعلي (ملء شاشة + صوت + كيبورد وماوس، من غير PIN):'),
              const SizedBox(height: 6),
              Row(children: [
                Expanded(
                  child: SelectableText(castUrl ?? '',
                      textDirection: TextDirection.ltr,
                      style: const TextStyle(
                          fontSize: 18, fontWeight: FontWeight.bold)),
                ),
                IconButton(
                  icon: const Icon(Icons.copy),
                  onPressed: castUrl == null
                      ? null
                      : () {
                          Clipboard.setData(ClipboardData(text: castUrl));
                          snack('تم نسخ عنوان وضع الكاست');
                        },
                ),
              ]),
              if (otherIps.isNotEmpty)
                Text(
                    'لو العنوان مفتحش جرب عنوان تاني للجهاز: ${otherIps.join('، ')}',
                    textDirection: TextDirection.ltr,
                    style: TextStyle(color: Colors.white.withAlpha(170))),
              if (clients == 0)
                Text(
                    'لسه مفيش تلفزيون متصل. اتأكد إن التلفزيون على نفس الواي فاي (نفس الراوتر) '
                    'وإن العنوان مكتوب بـ http:// وبعده البورت، ومفيش "عزل الأجهزة" مفعّل في الراوتر.',
                    style: TextStyle(color: Colors.orange.shade200)),
              const SizedBox(height: 8),
              if (httpRun) ...[
                Text(
                    'وضع HTTP (توافق): الاتصال مش مشفّر، واليوزر والباسورد بيتبعتوا '
                    'من غير تشفير على الشبكة. استخدمه على شبكتك الخاصة بس.',
                    style: TextStyle(color: Colors.amber.shade200)),
                if (fp.isNotEmpty) ...[
                  const SizedBox(height: 6),
                  Text('HTTPS شغال كمان على: https://$ip:$port',
                      textDirection: TextDirection.ltr,
                      style: TextStyle(color: Colors.white.withAlpha(170))),
                ],
              ] else ...[
              Text(
                    'اكتب العنوان كامل بـ https:// والبورت ($port). '
                    'أو اكتب $ip:8080 بس وهيتحوّل لـ HTTPS لوحده.',
                    style: TextStyle(color: Colors.amber.shade200)),
                const SizedBox(height: 8),
                Text(
                    'الاتصال مشفّر HTTPS بشهادة ذاتية: أول مرة المتصفح هيحذّرك، '
                    'اختار "متابعة/Advanced" مرة واحدة بس.',
                    style: TextStyle(color: Colors.white.withAlpha(170))),
                if (fp.isNotEmpty) ...[
                  const SizedBox(height: 6),
                  const Text('بصمة الشهادة (SHA-256) للتأكد:'),
                  SelectableText(fp,
                      textDirection: TextDirection.ltr,
                      style: const TextStyle(fontSize: 11)),
                ],
              ],
              const SizedBox(height: 8),
              Row(children: [
                Icon(audioOn ? Icons.volume_up : Icons.volume_off,
                    size: 20,
                    color: audioOn ? Colors.greenAccent : Colors.orange.shade300),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(audioOn
                      ? 'الصوت جاهز: اضغط زر "الصوت" في قايمة المتصفح (☰) عشان تشغله'
                      : 'الصوت مش متاح (محتاج أندرويد 10+ وإذن الميكروفون)'),
                ),
              ]),
              const SizedBox(height: 8),
              if (ip != null)
                Center(
                  child: Container(
                    color: Colors.white,
                    padding: const EdgeInsets.all(8),
                    child: QrImageView(
                      data: httpRun ? 'http://$ip:8080' : 'https://$ip:$port',
                      size: 150,
                      backgroundColor: Colors.white,
                    ),
                  ),
                ),
              if (ip != null)
                Padding(
                  padding: const EdgeInsets.only(top: 4),
                  child: Center(
                    child: Text('امسح الكود بالموبايل أو الكمبيوتر',
                        style: TextStyle(color: Colors.white.withAlpha(150))),
                  ),
                ),
              const SizedBox(height: 8),
              Text('مدير الملفات: ${httpRun ? 'http://$ip:8080' : 'https://$ip:$port'}/files',
                  textDirection: TextDirection.ltr,
                  style: TextStyle(color: Colors.white.withAlpha(170))),
              const SizedBox(height: 8),
              Text('هيطلب منك اليوزر والباسورد: ${userCtl.text}',
                  style: TextStyle(color: Colors.white.withAlpha(170))),
              const SizedBox(height: 10),
              Row(children: [
                const Icon(Icons.tv, size: 20),
                const SizedBox(width: 8),
                Text('الشاشات المتصلة: $clients'),
              ]),
              const SizedBox(height: 12),
              FilledButton.icon(
                style: FilledButton.styleFrom(
                    backgroundColor: Colors.red.shade700),
                onPressed: stop,
                icon: const Icon(Icons.stop_circle_outlined),
                label: const Text('إيقاف العرض'),
              ),
            ],
          )
        : Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              const Text(
                  '1) وصّل التاب والتلفزيون على نفس الواي فاي (أو شغّل الهوت سبوت).\n'
                  '2) اضغط ابدأ ووافق على تسجيل الشاشة.\n'
                  '3) افتح متصفح التلفزيون واكتب العنوان (https)، ووافق على تحذير الشهادة مرة، وادخل اليوزر والباسورد اللي حطيتهم تحت.\n\n'
                  'العرض بيشتغل على الشبكة المحلية بس، ومش محتاج إنترنت.'),
              const SizedBox(height: 10),
              if (ip == null)
                Text('مش متصل بواي فاي حاليًا',
                    style: TextStyle(color: Colors.orange.shade300))
              else
                Text('عنوان الجهاز على الشبكة: ${ips.isEmpty ? ip : ips.join('، ')}',
                    textDirection: TextDirection.ltr,
                    style: TextStyle(color: Colors.white.withAlpha(190))),
              const SizedBox(height: 14),
              TextField(
                controller: userCtl,
                textDirection: TextDirection.ltr,
                autocorrect: false,
                enableSuggestions: false,
                onChanged: (_) => credsSaved = false,
                decoration: const InputDecoration(
                  labelText: 'اسم المستخدم',
                  prefixIcon: Icon(Icons.person_outline),
                  border: OutlineInputBorder(),
                ),
              ),
              const SizedBox(height: 10),
              TextField(
                controller: passCtl,
                textDirection: TextDirection.ltr,
                obscureText: hidePass,
                autocorrect: false,
                enableSuggestions: false,
                onChanged: (_) => credsSaved = false,
                decoration: InputDecoration(
                  labelText: 'الباسورد (6 على الأقل)',
                  prefixIcon: const Icon(Icons.lock_outline),
                  border: const OutlineInputBorder(),
                  suffixIcon: IconButton(
                    icon: Icon(hidePass
                        ? Icons.visibility_outlined
                        : Icons.visibility_off_outlined),
                    onPressed: () => setState(() => hidePass = !hidePass),
                  ),
                ),
              ),
              SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text('وضع التوافق HTTP (للتلفزيونات القديمة)'),
                subtitle: const Text(
                    'استخدمه لو متصفح التلفزيون مش بيفتح HTTPS. أقل أمانًا: '
                    'مفيش تشفير، لكن لسه بيطلب يوزر وباسورد.'),
                value: httpPref,
                onChanged: busy
                    ? null
                    : (v) async {
                        setState(() => httpPref = v);
                        try {
                          await ch.invokeMethod('setHttp', {'on': v});
                        } catch (_) {}
                      },
              ),
              SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text('وضع الكاست التفاعلي (جديد)'),
                subtitle: const Text(
                    'التلفزيون يفتح العنوان فيعرض الشاشة كاملة بالصوت ويتحكم فيها كيبورد وماوس '
                    'التلفزيون مباشرة، من غير ما تكتب PIN. (متاح برضه على العنوان/cast)'),
                value: castPref,
                onChanged: busy
                    ? null
                    : (v) async {
                        setState(() => castPref = v);
                        try {
                          await ch.invokeMethod('setCast', {'on': v});
                        } catch (_) {}
                      },
              ),
              const SizedBox(height: 12),
              FilledButton.icon(
                onPressed: busy ? null : start,
                icon: const Icon(Icons.play_circle_outline),
                label: Text(busy ? 'جاري التشغيل...' : 'ابدأ العرض'),
              ),
            ],
          );

    final Widget controlBody = Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(children: [
          Icon(ctlOn ? Icons.check_circle : Icons.cancel_outlined,
              color: ctlOn ? Colors.greenAccent : Colors.orange.shade300),
          const SizedBox(width: 8),
          Expanded(
              child: Text(
                  ctlOn ? 'خدمة التحكم شغالة' : 'خدمة التحكم مش مفعلة')),
        ]),
        if (running && pin.isNotEmpty) ...[
          const SizedBox(height: 10),
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
            decoration: BoxDecoration(
              color: Colors.black26,
              borderRadius: BorderRadius.circular(12),
            ),
            child: Row(children: [
              const Text('رقم التحكم (PIN): '),
              SelectableText(pin,
                  textDirection: TextDirection.ltr,
                  style: const TextStyle(
                      fontSize: 24, fontWeight: FontWeight.bold)),
            ]),
          ),
        ],
        const SizedBox(height: 10),
        const Text(
            '1) فعّل خدمة "عرض الشاشة - التحكم" من إمكانية الوصول.\n'
            '2) في متصفح التلفزيون اضغط ☰ واكتب الـ PIN واضغط "تفعيل التحكم".\n'
            '3) كليك = لمسة، اسحب = سحب، عجلة الماوس = تمرير.\n'
            '4) كليك يمين = قايمة الخيارات. اضغط مطولًا (حوالي ثانية) من غير ما تحرك، وبعدين اسحب في نفس الحركة لنقل الأيقونات والتحديد.\n'
            '5) الرجوع من الزر اللي في القايمة أو زر الماوس الجانبي.\n\n'
            'وضع الكاست التفاعلي: في متصفح التلفزيون اضغط ☰ ثم "وضع الكاست" واكتب الـ PIN، '
            'أو افتح العنوان وزوّد في آخره #cast. هيشغّل ملء الشاشة والصوت والتحكم مرة واحدة، '
            'وتتحكم من كيبورد وماوس التلفزيون: Esc أو F1 رجوع، F2 الرئيسية، F3 التطبيقات، '
            'الأسهم وPage Up/Down للتمرير.'),
        const SizedBox(height: 12),
        FilledButton.tonalIcon(
          onPressed: openAccessibility,
          icon: const Icon(Icons.accessibility_new),
          label: const Text('فتح إعدادات إمكانية الوصول'),
        ),
        TextButton(
          onPressed: openAppInfo,
          child: const Text(
              'لو الخيار رمادي: افتح معلومات التطبيق واسمح بالإعدادات المقيدة'),
        ),
      ],
    );

    final Widget ftpBody = Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        if (ftpRun) ...[
          Row(children: [
            const Icon(Icons.check_circle, color: Colors.greenAccent),
            const SizedBox(width: 8),
            const Expanded(child: Text('سيرفر FTP شغال')),
          ]),
          const SizedBox(height: 8),
          SelectableText('ftp://${ip ?? '—'}:$ftpPort',
              textDirection: TextDirection.ltr,
              style: const TextStyle(fontSize: 18, fontWeight: FontWeight.bold)),
          const SizedBox(height: 6),
          Text('اليوزر: ${userCtl.text}  (نفس يوزر وباسورد العرض)',
              style: TextStyle(color: Colors.white.withAlpha(170))),
          const SizedBox(height: 6),
          Text('الأجهزة المتصلة: $ftpClients',
              style: TextStyle(color: Colors.white.withAlpha(170))),
          const SizedBox(height: 8),
          Text(
              'FTP مش مشفّر: اليوزر والباسورد والملفات بتتبعت من غير تشفير. '
              'استخدمه على شبكتك الخاصة بس.',
              style: TextStyle(color: Colors.amber.shade200)),
          const SizedBox(height: 12),
          FilledButton.icon(
            style: FilledButton.styleFrom(backgroundColor: Colors.red.shade700),
            onPressed: stopFtp,
            icon: const Icon(Icons.stop_circle_outlined),
            label: const Text('إيقاف الـ FTP'),
          ),
        ] else ...[
          const Text(
              'شغّل سيرفر FTP عشان تفتح ملفات الجهاز من الكمبيوتر أو التلفزيون أو أي جهاز على نفس الشبكة '
              '(FileZilla، مستكشف الملفات ftp://، أو أي تطبيق FTP).'),
          const SizedBox(height: 10),
          if (!storageOk)
            Padding(
              padding: const EdgeInsets.only(bottom: 8),
              child: Row(children: [
                Icon(Icons.warning_amber_rounded, color: Colors.orange.shade300),
                const SizedBox(width: 8),
                const Expanded(
                    child: Text('لازم تسمح للتطبيق بالوصول لكل ملفات الجهاز')),
                TextButton(
                    onPressed: openStorageAccess, child: const Text('اسمح')),
              ]),
            ),
          TextField(
            controller: ftpPortCtl,
            textDirection: TextDirection.ltr,
            keyboardType: TextInputType.number,
            decoration: const InputDecoration(
              labelText: 'البورت',
              prefixIcon: Icon(Icons.numbers),
              border: OutlineInputBorder(),
            ),
          ),
          SwitchListTile(
            contentPadding: EdgeInsets.zero,
            title: const Text('السماح بالرفع والتعديل والحذف'),
            subtitle: const Text('لو قفلته هيبقى قراءة وتحميل فقط'),
            value: ftpWrite,
            onChanged: (v) async {
              setState(() => ftpWrite = v);
              try {
                await ch.invokeMethod('setFtpWrite', {'on': v});
              } catch (_) {}
            },
          ),
          ListTile(
            contentPadding: EdgeInsets.zero,
            leading: const Icon(Icons.folder_open),
            title: const Text('مجلد المشاركة'),
            subtitle: Text(
                shareRoot.isEmpty ? 'كل ذاكرة الجهاز' : shareRoot,
                textDirection: TextDirection.ltr),
            trailing: TextButton(
                onPressed: pickShareFolder, child: const Text('تغيير')),
          ),
          const Divider(),
          const Text('يوزر قراءة فقط (اختياري): يشوف ويحمّل من غير تعديل',
              style: TextStyle(fontWeight: FontWeight.bold)),
          const SizedBox(height: 6),
          TextField(
            controller: roUserCtl,
            textDirection: TextDirection.ltr,
            autocorrect: false,
            enableSuggestions: false,
            decoration: const InputDecoration(
              labelText: 'يوزر القراءة فقط',
              border: OutlineInputBorder(),
            ),
          ),
          const SizedBox(height: 8),
          TextField(
            controller: roPassCtl,
            textDirection: TextDirection.ltr,
            autocorrect: false,
            enableSuggestions: false,
            decoration: const InputDecoration(
              labelText: 'باسورد القراءة فقط (6 على الأقل)',
              border: OutlineInputBorder(),
            ),
          ),
          Align(
            alignment: AlignmentDirectional.centerEnd,
            child: TextButton(onPressed: saveRo, child: const Text('حفظ')),
          ),
          const Text(
              'ليوزر القراءة فقط: ادخل على FTP أو على صفحة /files في متصفح العرض.',
              style: TextStyle(fontSize: 13)),
          const Divider(),
          SwitchListTile(
            contentPadding: EdgeInsets.zero,
            title: const Text('تشفير FTPS (AUTH TLS)'),
            subtitle: const Text(
                'يخلي FileZilla وغيره يشفّر اليوزر والباسورد والملفات. بيستخدم نفس شهادة HTTPS (هيطلب موافقة مرة).'),
            value: ftpsPref,
            onChanged: (v) async {
              setState(() {
                ftpsPref = v;
                if (!v) ftpsReq = false;
              });
              await setPref('ftps', v);
              if (!v) await setPref('ftpsReq', false);
            },
          ),
          if (ftpsPref)
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('إجبار التشفير'),
              subtitle: const Text('يرفض أي اتصال FTP من غير تشفير'),
              value: ftpsReq,
              onChanged: (v) async {
                setState(() => ftpsReq = v);
                await setPref('ftpsReq', v);
              },
            ),
          const SizedBox(height: 4),
          Text('بيستخدم نفس اليوزر والباسورد اللي فوق في قسم العرض.',
              style: TextStyle(color: Colors.white.withAlpha(150))),
          const SizedBox(height: 12),
          FilledButton.icon(
            onPressed: ftpBusy ? null : startFtp,
            icon: const Icon(Icons.folder_shared),
            label: Text(ftpBusy ? 'جاري التشغيل...' : 'تشغيل FTP'),
          ),
        ],
      ],
    );

    final Widget connsBody = conns.isEmpty
        ? Text('مفيش أجهزة متصلة دلوقتي',
            style: TextStyle(color: Colors.white.withAlpha(170)))
        : Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              for (final c in conns)
                ListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  leading: Icon(c['kind'] == 'FTP'
                      ? Icons.folder_shared_outlined
                      : Icons.tv),
                  title: Text('${c['ip']}', textDirection: TextDirection.ltr),
                  subtitle: Text('${c['kind']} • من ${since(c['since'])}'),
                  trailing: PopupMenuButton<String>(
                    onSelected: (v) => kick(c['id'] as int, v == 'ban'),
                    itemBuilder: (_) => const [
                      PopupMenuItem(value: 'kick', child: Text('طرد')),
                      PopupMenuItem(
                          value: 'ban', child: Text('طرد وحظر 15 دقيقة')),
                    ],
                  ),
                ),
              Align(
                alignment: AlignmentDirectional.centerEnd,
                child: TextButton(
                    onPressed: clearBans,
                    child: const Text('إلغاء كل الحظر')),
              ),
            ],
          );

    final Widget advBody = Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const Text('جودة العرض', style: TextStyle(fontWeight: FontWeight.bold)),
        const SizedBox(height: 8),
        SegmentedButton<int>(
          segments: const [
            ButtonSegment(value: 540, label: Text('اقتصادي')),
            ButtonSegment(value: 720, label: Text('متوازن')),
            ButtonSegment(value: 1080, label: Text('عالي')),
          ],
          selected: {preset},
          onSelectionChanged: (v) async {
            setState(() => preset = v.first);
            await setPref('preset', v.first);
          },
        ),
        const SizedBox(height: 4),
        Text(
            'اقتصادي (540p) للواي فاي الضعيف، متوازن (720p)، عالي (1080p) للتلفزيونات الكبيرة. بيتغير فورًا والعرض شغال.',
            style: TextStyle(color: Colors.white.withAlpha(150), fontSize: 13)),
        const Divider(height: 24),
        Row(children: [
          const Expanded(child: Text('إيقاف تلقائي لو مفيش أجهزة متصلة')),
          DropdownButton<int>(
            value: idleMin,
            items: const [
              DropdownMenuItem(value: 0, child: Text('مقفول')),
              DropdownMenuItem(value: 5, child: Text('5 دقايق')),
              DropdownMenuItem(value: 15, child: Text('15 دقيقة')),
              DropdownMenuItem(value: 30, child: Text('30 دقيقة')),
              DropdownMenuItem(value: 60, child: Text('ساعة')),
            ],
            onChanged: (v) async {
              if (v == null) return;
              setState(() => idleMin = v);
              await setPref('idleMin', v);
            },
          ),
        ]),
        SwitchListTile(
          contentPadding: EdgeInsets.zero,
          title: const Text('تعتيم شاشة التاب أثناء العرض'),
          subtitle: const Text(
              'بيخفض إضاءة التاب لأقل درجة لتوفير البطارية والعرض كمان شغال. محتاج إذن "الظهور فوق التطبيقات"، وبعض الأجهزة ممكن تتجاهله.'),
          value: dimPref,
          onChanged: (v) async {
            setState(() => dimPref = v);
            await setPref('dim', v);
          },
        ),
        const SizedBox(height: 4),
        Text(
            'تلميح: ضيف زر "عرض الشاشة" في لوحة الإعدادات السريعة (اسحب من فوق ← قلم التعديل) عشان تبدأ العرض بضغطة من غير ما تفتح التطبيق. لازم اليوزر والباسورد يكونوا محفوظين.',
            style: TextStyle(color: Colors.white.withAlpha(150), fontSize: 13)),
      ],
    );

    return Scaffold(
      appBar: AppBar(
        title: const Text('عرض الشاشة على التلفزيون'),
        centerTitle: true,
        actions: [
          checking
              ? const Padding(
                  padding: EdgeInsets.all(14),
                  child: SizedBox(
                      width: 22,
                      height: 22,
                      child: CircularProgressIndicator(strokeWidth: 2.5)),
                )
              : IconButton(
                  tooltip: 'تحديث البرنامج',
                  onPressed: onUpdatePressed,
                  icon: Badge(
                    isLabelVisible: update != null,
                    child: const Icon(Icons.system_update),
                  ),
                ),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          section(Icons.cast_connected,
              'العرض عبر المتصفح (يشتغل مع أي تلفزيون)', browserBody),
          section(Icons.mouse, 'التحكم بالماوس من الشاشة الكبيرة', controlBody),
          section(
            Icons.cast,
            'الكاست المباشر (Smart View / Cast / Miracast)',
            Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                const Text(
                    'لو التلفزيون بيدعم الكاست، هيتعرض بالصوت كمان. اختار التلفزيون من القايمة.'),
                const SizedBox(height: 12),
                FilledButton.tonalIcon(
                  onPressed: openCast,
                  icon: const Icon(Icons.settings_cell),
                  label: const Text('فتح إعدادات الكاست'),
                ),
              ],
            ),
          ),
          section(Icons.devices, 'الأجهزة المتصلة', connsBody),
          section(Icons.tune, 'إعدادات متقدمة', advBody),
          section(
            Icons.folder_shared_outlined,
            'مشاركة الملفات عبر FTP',
            ftpBody,
          ),
          section(
            Icons.new_releases_outlined,
            'ما الجديد في التطبيق',
            Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                for (final f in kWhatsNew)
                  Padding(
                    padding: const EdgeInsets.symmetric(vertical: 3),
                    child: Row(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        const Padding(
                          padding: EdgeInsets.only(top: 2),
                          child: Icon(Icons.check_circle,
                              size: 16, color: Colors.greenAccent),
                        ),
                        const SizedBox(width: 8),
                        Expanded(child: Text(f)),
                      ],
                    ),
                  ),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 8),
            child: Text(
              'ملحوظة: الصوت في المتصفح بيشتغل على أندرويد 10+ بس، وبعض التطبيقات بتمنع التقاط صوتها. للصوت الكامل استخدم الكاست.',
              style: TextStyle(color: Colors.white.withAlpha(150)),
            ),
          ),
          if (curName.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(top: 8, left: 8, right: 8),
              child: Text(
                'الإصدار $curName',
                style: TextStyle(color: Colors.white.withAlpha(110)),
              ),
            ),
        ],
      ),
    );
  }
}
