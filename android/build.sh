#!/bin/bash
set -e
cd "$(dirname "$0")"
export JAVA_HOME=$PWD/tools/jdk
export PATH=$JAVA_HOME/bin:$PATH
BT=$PWD/tools/sdk/build-tools/34.0.0
AJAR=$PWD/tools/sdk/platforms/android-34/android.jar
rm -rf build && mkdir -p build/res build/classes build/dex
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I $AJAR --manifest AndroidManifest.xml \
  --min-sdk-version 26 --target-sdk-version 34 \
  --version-code 5 --version-name 1.4 build/res.zip
find src -name '*.java' > build/sources.txt
$JAVA_HOME/bin/javac -encoding UTF-8 --release 8 -cp $AJAR -d build/classes @build/sources.txt
$BT/d8 --lib $AJAR --min-api 26 --output build/dex $(find build/classes -name '*.class')
cd build && zip -q base.apk dex/classes.dex && cd ..
# rename classes.dex to root
python3 - <<'PY'
import zipfile, shutil
src='build/base.apk'; dst='build/unsigned.apk'
zin=zipfile.ZipFile(src); zout=zipfile.ZipFile(dst,'w')
for item in zin.infolist():
    data=zin.read(item.filename)
    name='classes.dex' if item.filename=='dex/classes.dex' else item.filename
    # Preserve aapt2 compression per entry: resources.arsc MUST stay STORED
    # (targetSdk>=30 install requirement); deflating it caused -124 install failure.
    info=zipfile.ZipInfo(name, date_time=item.date_time)
    info.compress_type=item.compress_type
    info.external_attr=item.external_attr
    zout.writestr(info,data)
zout.close(); zin.close()
PY
$BT/zipalign -f 4 build/unsigned.apk build/aligned.apk
if [ ! -f debug.keystore ]; then
  $JAVA_HOME/bin/keytool -genkeypair -keystore debug.keystore -storepass android \
    -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=FreeMusic,O=FreeMusic,C=CN"
fi
$BT/apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out free-music-v1.4.apk build/aligned.apk
echo BUILD_OK
ls -lh free-music-v1.4.apk
