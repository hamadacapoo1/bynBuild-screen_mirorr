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
    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/>
    '''
svc = '''<service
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
