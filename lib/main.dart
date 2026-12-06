import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'config.dart';

void main() => runApp(const App());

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
  UpdateInfo(this.build, this.tag, this.notes, this.apkUrl);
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
  int port = 8080;
  String pin = '';
  bool ctlOn = false;
  String? ip;
  Timer? timer;
  int curBuild = 0;
  String curName = '';
  bool checking = false;
  UpdateInfo? update;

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
    super.dispose();
  }

  Future<void> init() async {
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
      for (final a in (j['assets'] as List? ?? [])) {
        final n = (a['name'] ?? '') as String;
        if (n.endsWith('.apk')) {
          url = a['browser_download_url'] as String?;
          break;
        }
      }
      if (url == null) return null;
      return UpdateInfo(build, tag, ((j['body'] ?? '') as String).trim(), url);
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

  void showUpdateDialog(UpdateInfo u) {
    showDialog(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('تحديث جديد متاح'),
        content: SingleChildScrollView(
          child: Text(
              'الإصدار ${u.build}${u.notes.isEmpty ? '' : '\n\n${u.notes}'}'),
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
        port = (m['port'] as int?) ?? 8080;
        pin = (m['pin'] as String?) ?? '';
        ctlOn = m['control'] == true;
      });
    } catch (_) {}
  }

  Future<void> start() async {
    if (ip == null) {
      snack('مش متصل بواي فاي. اتصل بشبكة أو شغّل الهوت سبوت الأول');
      return;
    }
    setState(() => busy = true);
    try {
      final ok = await ch.invokeMethod<bool>('start');
      if (ok != true) snack('لازم توافق على صلاحية تسجيل الشاشة');
    } on PlatformException catch (e) {
      snack('حصل خطأ: ${e.message}');
    }
    await Future.delayed(const Duration(milliseconds: 700));
    await refresh();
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
    final url = ip == null ? null : 'http://$ip:$port';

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
                  '1) وصّل التاب والتلفزيون على نفس الواي فاي.\n'
                  '2) اضغط ابدأ ووافق على تسجيل الشاشة.\n'
                  '3) افتح متصفح التلفزيون واكتب العنوان اللي هيظهر.'),
              if (ip == null) ...[
                const SizedBox(height: 10),
                Text('مش متصل بواي فاي حاليًا',
                    style: TextStyle(color: Colors.orange.shade300)),
              ],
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
            '3) كليك = لمسة، اسحب = سحب، عجلة الماوس = تمرير، كليك يمين = رجوع.'),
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
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 8),
            child: Text(
              'ملحوظة: العرض عبر المتصفح بدون صوت. للصوت استخدم الكاست.',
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
