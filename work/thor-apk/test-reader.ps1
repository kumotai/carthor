$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$java = 'C:/Program Files/Java/jdk-23/bin'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$tempRoot = (Resolve-Path -LiteralPath $env:TEMP).Path
$classes = New-Item -ItemType Directory -Path (Join-Path $tempRoot ('carthor-tests-' + [Guid]::NewGuid()))
Push-Location $root
try {
    & (Join-Path $PSScriptRoot 'build-reader.ps1')
    $production = (Resolve-Path work/thor-apk/native.jar).Path
    $hostClasses = "$production;$($classes.FullName)"
    $tests = @(
        'CartridgePagesTest', 'CartridgeStartupTest', 'DsCatalogTest',
        'DsImageTest', 'DsNandBackupTest', 'DsSaveContentTest', 'DsSaveReaderTest', 'GameCacheTest',
        'GameReadStreamTest', 'SessionConflictTest'
    )
    $sources = $tests | ForEach-Object { "work/thor-apk/provider-test/$_.java" }
    $card1Sources = (Get-ChildItem work/thor-apk/card1-test -Filter '*.java' -Recurse).FullName
    & "$java/javac.exe" -cp $production -d $classes.FullName $sources $card1Sources work/thor-apk/ui-test/Card1SectorRoundTrip.java
    $package = 'com.kouzex.thorsms4'
    & "$java/java.exe" -cp $hostClasses "$package.DsSaveReaderTest" work/thor-sim/AYWE-header.bin work/thor-sim/IPGJ-header.bin work/thor-sim/IREO-header.bin work/thor-apk/VAAV-header.bin
    & "$java/java.exe" -cp $hostClasses "$package.DsSaveContentTest" 'outputs/thor-sms4/Pokemon SoulSilver (JP) 261208-215001.sav' 'outputs/thor-sms4/POKEMON B2 (IREO) 261208-223530.sav'
    & "$java/java.exe" -cp $hostClasses "$package.DsCatalogTest" work/thor-apk/assets/nds-checksums.bin work/thor-sim/IPGJ-verified.nds work/thor-apk/ALWU-read.part
    & "$java/java.exe" -cp $hostClasses "$package.DsImageTest" work/thor-sim/IPGJ-first-bus.bin work/thor-sim/IPGJ-verified.nds work/thor-sim/IPGJ-header.bin work/thor-sim/nds-reference-table.bin 'outputs/thor-sms4/Tak 3 DS development cart (A3TE).nds'
    & "$java/java.exe" -cp $hostClasses "$package.SessionConflictTest" 'outputs/thor-sms4/Art Academy EU (VAAV) original.sav' work/thor-apk/art-desmume-verified.dsv
    foreach ($test in 'CartridgePagesTest', 'DsNandBackupTest', 'GameCacheTest') {
        & "$java/java.exe" -cp $hostClasses "$package.$test"
    }
    foreach ($test in 'CartridgeStartupTest', 'GameReadStreamTest') {
        & "$java/java.exe" -cp $hostClasses "com.kouzex.thortest.$test"
    }
    # The Card1 tests use a simulated ReaderUsb in place of Android's USB host implementation.
    foreach ($test in 'Card1Check', 'Card1SectorRoundTripCheck') {
        & "$java/java.exe" -cp "$($classes.FullName);$production" "$package.$test"
    }
} finally {
    Pop-Location
    $resolved = Get-Item -LiteralPath $classes.FullName
    if ($resolved.Parent.FullName -eq $tempRoot -and $resolved.Name -like 'carthor-tests-*') {
        Remove-Item -LiteralPath $resolved.FullName -Recurse -Force
    }
}
