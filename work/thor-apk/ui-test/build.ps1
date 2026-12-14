$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$root = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$previousJava = $env:JAVA_HOME
$env:JAVA_HOME = 'C:/Program Files/Java/jdk-23'
$build = (New-Item -ItemType Directory -Force -Path (Join-Path $PSScriptRoot 'build')).FullName
try {
    $tools = Join-Path $root 'work/android-15'
    $android = Join-Path $root 'work/android-35/android.jar'
    $appClasses = Join-Path $root 'work/thor-apk/native.jar'
    $sources = (Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*.java' -File).FullName
    & "$env:JAVA_HOME/bin/javac.exe" --release 8 -classpath "$android;$appClasses" -d $build $sources
    & "$env:JAVA_HOME/bin/jar.exe" cf "$build/test.jar" -C $build com
    & "$tools/d8.bat" --min-api 26 --lib $android --output $build "$build/test.jar"
    & "$tools/aapt.exe" package -f -M "$PSScriptRoot/AndroidManifest.xml" -I $android -F "$build/raw.apk"
    Push-Location $build
    try { & "$tools/aapt.exe" add raw.apk classes.dex } finally { Pop-Location }
    & "$tools/zipalign.exe" -f 4 "$build/raw.apk" "$build/aligned.apk"
    $sign = @('sign', '--ks', "$root/work/thor-apk/test.jks", '--ks-pass', 'pass:android',
        '--out', "$build/Carthor-UI-Test.apk", "$build/aligned.apk")
    & "$tools/apksigner.bat" @sign
    & "$tools/apksigner.bat" verify "$build/Carthor-UI-Test.apk"
} finally {
    $env:JAVA_HOME = $previousJava
}
