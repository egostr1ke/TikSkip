#!/usr/bin/env bash
# Builds into a temporary directory with ordinary local debug signing; no CI, keys, or release.
set -euo pipefail
repo="$(cd "$(dirname "$0")/../.." && pwd)"
out="${1:?Supply an absolute APK output path outside the repository}"
case "$out" in /*) ;; *) echo "Use an absolute output path" >&2; exit 2 ;; esac
case "$(realpath -m "$out")" in "$repo"/*) echo "Keep APK outside the repo" >&2; exit 2 ;; esac
: "${ANDROID_HOME:?Set ANDROID_HOME to an installed SDK with platform 35}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
unzip -qo "$repo/TikSkip-GitHub.zip" -d "$tmp"
cp "$repo"/updates/{MainActivity,AudioProbe,AdDetector}.kt "$tmp/app/src/main/java/com/tikskip/"
mkdir -p "$tmp/app/src/main/res/drawable" "$tmp/app/src/main/res/xml" "$tmp/app/src/main/assets"
cp "$repo/updates/icon.xml" "$tmp/app/src/main/res/drawable/tikskip_icon.xml"
cat > "$tmp/app/src/main/res/xml/ocr_service.xml" <<'XML'
<accessibility-service xmlns:android="http://schemas.android.com/apk/res/android" android:accessibilityEventTypes="typeWindowStateChanged|typeViewScrolled" android:accessibilityFeedbackType="feedbackGeneric" android:canTakeScreenshot="true" android:canPerformGestures="true" android:canRetrieveWindowContent="true" android:notificationTimeout="100"/>
XML
python3 - "$tmp" <<'PY'
from pathlib import Path
import os,sys
root=Path(sys.argv[1])
p=root/'app/src/main/AndroidManifest.xml'
s=p.read_text()
permissions=('RECORD_AUDIO','FOREGROUND_SERVICE','FOREGROUND_SERVICE_MEDIA_PROJECTION','POST_NOTIFICATIONS')
s=s.replace('<application ', ''.join(f'<uses-permission android:name="android.permission.{n}"/>' for n in permissions)+'<application android:icon="@drawable/tikskip_icon" ',1)
s=s.replace('</application>', '<service android:name=".AudioProbe" android:exported="false" android:foregroundServiceType="mediaProjection"/><service android:name=".AdDetector" android:label="TikSkip OCR" android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE" android:exported="true"><intent-filter><action android:name="android.accessibilityservice.AccessibilityService"/></intent-filter><meta-data android:name="android.accessibilityservice" android:resource="@xml/ocr_service"/></service></application>')
p.write_text(s)
p=root/'app/build.gradle'
p.write_text(p.read_text().replace("versionCode 1; versionName '1.0'","versionCode 2; versionName '2.0'")+"\ndependencies { implementation 'com.google.mlkit:text-recognition:16.0.1' }\n")
if os.environ.get('TIKSKIP_AUDIT_SIDE_BY_SIDE') == '1':
    manifest=root/'app/src/main/AndroidManifest.xml'
    manifest.write_text(manifest.read_text().replace('android:label="TikSkip"', 'android:label="TikSkip Audit 5"').replace('android:label="TikSkip OCR"', 'android:label="TikSkip Audit 5 OCR"'))
    with p.open('a') as f:
        f.write("android { buildTypes { debug { applicationIdSuffix '.audit5' } } }\n")
PY
font="https://raw.githubusercontent.com/google/fonts/main/ofl/comfortaa"
curl -fLsS "$font/Comfortaa%5Bwght%5D.ttf" -o "$tmp/app/src/main/assets/Comfortaa.ttf"
curl -fLsS "$font/OFL.txt" -o "$tmp/app/src/main/assets/Comfortaa-OFL.txt"
# Isolated standard debug keystore: do not touch an existing Android user keystore.
mkdir -p "$tmp/android-user" "$tmp/isolated-home"
export ANDROID_USER_HOME="$tmp/android-user"
unset ANDROID_SDK_HOME
(cd "$tmp" && "${GRADLE:-gradle}" --no-daemon -Duser.home="$tmp/isolated-home" assembleDebug -Pandroid.useAndroidX=true)
mkdir -p "$(dirname "$out")"
cp "$tmp/app/build/outputs/apk/debug/app-debug.apk" "$out"
