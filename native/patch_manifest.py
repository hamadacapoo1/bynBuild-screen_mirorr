import os
import re

p = 'android/app/src/main/AndroidManifest.xml'
s = open(p, encoding='utf-8').read()

perms = '''<uses-permission android:name="android.permission.INTERNET"/>
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION"/>
    <uses-permission android:name="android.permission.WAKE_LOCK"/>
    <uses-permission android:name="android.permission.RECORD_AUDIO"/>
    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC"/>
    <uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE"/>
    <uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW"/>
    <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32"/>
    <uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE" android:maxSdkVersion="29"/>
    '''
svc = '''<service
            android:name=".CastTileService"
            android:exported="true"
            android:icon="@android:drawable/ic_menu_slideshow"
            android:label="عرض الشاشة"
            android:permission="android.permission.BIND_QUICK_SETTINGS_TILE">
            <intent-filter>
                <action android:name="android.service.quicksettings.action.QS_TILE"/>
            </intent-filter>
        </service>
        <service
            android:name=".FtpService"
            android:exported="false"
            android:foregroundServiceType="dataSync"/>
        <service
            android:name=".MirrorService"
            android:exported="false"
            android:foregroundServiceType="mediaProjection"/>
        <service
            android:name=".RemoteControlService"
            android:exported="true"
            android:label="عرض الشاشة - التحكم"
            android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
            <intent-filter>
                <action android:name="android.accessibilityservice.AccessibilityService"/>
            </intent-filter>
            <meta-data
                android:name="android.accessibilityservice"
                android:resource="@xml/accessibility_config"/>
        </service>
        <provider
            android:name="androidx.core.content.FileProvider"
            android:authorities="${applicationId}.fileprovider"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data
                android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/file_paths"/>
        </provider>
    '''

s = s.replace('<application', perms + '<application', 1)
s = s.replace('</application>', svc + '</application>', 1)
s = re.sub(r'android:label="[^"]*"', 'android:label="عرض الشاشة"', s, count=1)
open(p, 'w', encoding='utf-8').write(s)

# make sure androidx.core (FileProvider) is on the classpath
deps = {
    'android/app/build.gradle': "\ndependencies {\n    implementation 'androidx.core:core:1.13.1'\n}\n",
    'android/app/build.gradle.kts': '\ndependencies {\n    implementation("androidx.core:core:1.13.1")\n}\n',
}
for f, d in deps.items():
    if os.path.exists(f):
        with open(f, 'a', encoding='utf-8') as fh:
            fh.write(d)

# ---- fixed signing key: every build is signed with the same key, so a new
# version installs over the old one without uninstalling ----
import shutil

shutil.copy('native/debug.keystore', 'android/app/fixed.keystore')

groovy_block = '''    signingConfigs {
        fixed {
            storeFile file("fixed.keystore")
            storePassword "android"
            keyAlias "androiddebugkey"
            keyPassword "android"
        }
    }

'''
kts_block = '''    signingConfigs {
        create("fixed") {
            storeFile = file("fixed.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

'''
pat = re.compile(r'signingConfig\s*=?\s*signingConfigs(\.debug|\.getByName\("debug"\))')
for f, block, repl in (
    ('android/app/build.gradle', groovy_block, 'signingConfig signingConfigs.fixed'),
    ('android/app/build.gradle.kts', kts_block, 'signingConfig = signingConfigs.getByName("fixed")'),
):
    if not os.path.exists(f):
        continue
    t = open(f, encoding='utf-8').read()
    t2, n = pat.subn(repl, t)
    if n == 0:
        print('signing: pattern not found in', f, '- falling back to ~/.android/debug.keystore')
        continue
    t2 = re.sub(r'(\n)([ \t]*buildTypes\s*\{)', lambda m: '\n' + block + m.group(2), t2, count=1)
    open(f, 'w', encoding='utf-8').write(t2)
    print('signing: fixed key applied in', f)
