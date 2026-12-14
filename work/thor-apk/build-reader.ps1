$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
Push-Location (Join-Path $PSScriptRoot '../..')
try {
    $env:JAVA_HOME='C:/Program Files/Java/jdk-23'
    $bt=(Resolve-Path work/android-15).Path
    $jar=(Resolve-Path work/android-35/android.jar).Path
    $nativeAssets=New-Item -ItemType Directory -Force -Path work/thor-apk/native-assets
    foreach($name in 'nds-reference-table.bin','twl-reference-table.bin','nds-checksums.bin'){
        Copy-Item -LiteralPath "work/thor-apk/assets/$name" -Destination $nativeAssets.FullName -Force
    }
    Copy-Item -LiteralPath 'work/nabu-sms4/src/lib/drivers/sms4/eeprom-capacities.json' -Destination $nativeAssets.FullName -Force
    foreach($license in 'LICENSE-APACHE','LICENSE-MIT'){
        Copy-Item -LiteralPath "work/save3ds-upstream/$license" -Destination (Join-Path $nativeAssets.FullName "save3ds-$license") -Force
    }
    $toolchain=(Resolve-Path work/carthor-native-toolchain).Path
    $previousCargo=$env:CARGO_HOME
    $previousRustup=$env:RUSTUP_HOME
    try {
        $env:CARGO_HOME=Join-Path $toolchain 'cargo'
        $env:RUSTUP_HOME=Join-Path $toolchain 'rustup'
        & "$toolchain/cargo/bin/rustup.exe" run stable cargo rustc --manifest-path work/save3ds-upstream/Cargo.toml -p libsave3ds --lib --features carthor-legacy --target aarch64-linux-android --crate-type staticlib --locked --offline --release
    } finally {
        $env:CARGO_HOME=$previousCargo
        $env:RUSTUP_HOME=$previousRustup
    }
    $nativeLib=New-Item -ItemType Directory -Force -Path work/thor-apk/native-libs/lib/arm64-v8a
    $clang="$toolchain/android-ndk-r27d/toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android26-clang.cmd"
    & $clang -O2 -shared -fvisibility=hidden '-Wl,--exclude-libs,ALL' '-Wl,-z,max-page-size=16384' '-Wl,--no-undefined' work/thor-apk/legacy-save-jni.c work/save3ds-upstream/target/aarch64-linux-android/release/liblibsave3ds.a -ldl -llog -lm -o (Join-Path $nativeLib.FullName 'libcarthor_save.so')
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
    if ($assets -notcontains 'lib/arm64-v8a/libcarthor_save.so') { throw 'Azahar save decoder missing from signed APK.' }
    if ($assets -match '\.(html|css|js)$') { throw 'Web assets found in native APK.' }
    $binary = [Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes((Resolve-Path 'work/thor-apk/dex/classes.dex')))
    if ($binary.Contains('Landroid/webkit/')) { throw 'WebView class found in native APK.' }
} finally {Pop-Location}
