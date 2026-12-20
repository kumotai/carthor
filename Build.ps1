param([Parameter(Mandatory)][string]$BuildTools,[Parameter(Mandatory)][string]$AndroidJar,[switch]$RebuildNative)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
Push-Location $PSScriptRoot
try {
    if (!$env:JAVA_HOME) { throw 'Set JAVA_HOME to JDK 23.' }
    $bt=(Resolve-Path $BuildTools).Path
    $jar=(Resolve-Path $AndroidJar).Path
    $nativeAssets=New-Item -ItemType Directory -Force -Path work/thor-apk/native-assets
    foreach($name in 'nds-reference-table.bin','twl-reference-table.bin','nds-checksums.bin'){
        Copy-Item -LiteralPath "work/thor-apk/assets/$name" -Destination $nativeAssets.FullName -Force
    }
    Copy-Item -LiteralPath 'work/nabu-sms4/src/lib/drivers/sms4/eeprom-capacities.json' -Destination $nativeAssets.FullName -Force
    foreach($name in 'gbflash-gba-catalog.json','gbflash-notices.txt','usb-serial-MIT.txt'){
        Copy-Item -LiteralPath "work/thor-apk/assets/$name" -Destination $nativeAssets.FullName -Force
    }
    Copy-Item -LiteralPath 'LICENSE' -Destination (Join-Path $nativeAssets.FullName 'CARTHOR-LICENSE') -Force
    foreach($notice in 'LICENSE','THIRD-PARTY-LICENSES'){
        Copy-Item -LiteralPath "work/nabu-sms4/$notice" -Destination (Join-Path $nativeAssets.FullName "nabu-tools-$notice") -Force
    }
    foreach($license in 'LICENSE-APACHE','LICENSE-MIT'){
        Copy-Item -LiteralPath "work/save3ds-upstream/$license" -Destination (Join-Path $nativeAssets.FullName "save3ds-$license") -Force
    }
    if ($RebuildNative) {
        & cargo rustc --manifest-path work/save3ds-upstream/Cargo.toml -p libsave3ds --lib --features carthor-legacy --target aarch64-linux-android --crate-type staticlib --locked --release
        $clang=Join-Path $env:ANDROID_NDK_HOME 'toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android26-clang.cmd'
        & $clang -O2 -shared -fvisibility=hidden '-Wl,--exclude-libs,ALL' '-Wl,-z,max-page-size=16384' '-Wl,--no-undefined' work/thor-apk/legacy-save-jni.c work/save3ds-upstream/target/aarch64-linux-android/release/liblibsave3ds.a -ldl -llog -lm -o work/thor-apk/native-libs/lib/arm64-v8a/libcarthor_save.so
    }
    New-Item -ItemType Directory -Force work/thor-apk/dex,outputs/thor-sms4 | Out-Null
    if (!(Test-Path work/thor-apk/test.jks)) {
        & "$env:JAVA_HOME/bin/keytool" -genkeypair -alias carthor -keyalg RSA -keysize 3072 -validity 3650 -dname 'CN=CARTHOR local build' -storepass android -keypass android -keystore work/thor-apk/test.jks
    }
    $nativeClasses=New-Item -ItemType Directory -Force -Path work/thor-apk/native-classes
    Get-ChildItem -LiteralPath $nativeClasses.FullName -Filter '*.class' -File -Recurse | ForEach-Object {
        Remove-Item -LiteralPath $_.FullName
    }
    $generated=New-Item -ItemType Directory -Force -Path work/thor-apk/generated
    & "$bt/aapt.exe" package -f -m -J $generated.FullName -M work/thor-apk/AndroidManifest.xml -S work/thor-apk/res -A $nativeAssets.FullName -I $jar -F work/thor-apk/raw.apk
    $sources=@((Get-ChildItem work/thor-apk/*.java).FullName) + @((Get-ChildItem work/thor-apk/melonds-wire/*.java).FullName) + @((Get-ChildItem $generated.FullName -Recurse -Filter R.java).FullName)
    & "$env:JAVA_HOME/bin/javac" --release 8 -classpath $jar -d $nativeClasses.FullName $sources
    & "$env:JAVA_HOME/bin/jar" cf work/thor-apk/native.jar -C $nativeClasses.FullName .
    & "$bt/d8.bat" --min-api 26 --lib $jar --output work/thor-apk/dex work/thor-apk/native.jar
    Push-Location work/thor-apk/dex
    try { & "$bt/aapt.exe" add ../raw.apk classes.dex } finally { Pop-Location }
    Push-Location work/thor-apk/native-libs
    try { & "$bt/aapt.exe" add ../raw.apk lib/arm64-v8a/libcarthor_save.so } finally { Pop-Location }
    & "$bt/zipalign.exe" -f 4 work/thor-apk/raw.apk work/thor-apk/aligned.apk
    & "$bt/apksigner.bat" sign --ks work/thor-apk/test.jks --ks-pass pass:android --out outputs/thor-sms4/Thor-DS-Reader.apk work/thor-apk/aligned.apk
    & "$bt/apksigner.bat" verify outputs/thor-sms4/Thor-DS-Reader.apk
    $assets = & "$bt/aapt.exe" list outputs/thor-sms4/Thor-DS-Reader.apk
    if ($assets -notcontains 'assets/nds-checksums.bin') { throw 'DS checksum catalog missing from signed APK.' }
    if ($assets -notcontains 'assets/gbflash-gba-catalog.json') { throw 'GBA cartridge catalog missing from signed APK.' }
    if ($assets -notcontains 'lib/arm64-v8a/libcarthor_save.so') { throw 'Azahar save decoder missing from signed APK.' }
    foreach ($noticeAsset in 'CARTHOR-LICENSE','nabu-tools-LICENSE','nabu-tools-THIRD-PARTY-LICENSES','save3ds-LICENSE-APACHE','save3ds-LICENSE-MIT') {
        if ($assets -notcontains "assets/$noticeAsset") { throw "License notice missing from signed APK: $noticeAsset" }
    }
    if ($assets -match '\.(html|css|js)$') { throw 'Web assets found in native APK.' }
    $binary = [Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes((Resolve-Path 'work/thor-apk/dex/classes.dex')))
    if ($binary.Contains('Landroid/webkit/')) { throw 'WebView class found in native APK.' }
} finally {Pop-Location}
