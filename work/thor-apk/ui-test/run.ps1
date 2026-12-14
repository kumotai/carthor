param(
    [Parameter(Mandatory)][string]$Serial,
    [int]$Display = 0,
    [ValidateSet('disconnected', 'empty', '3ds')][string]$Expected = 'disconnected',
    [ValidatePattern('^[0-9a-fA-F]{64}$')][string]$Card1Sha256
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$root = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$adb = Join-Path $root 'work/platform-tools/adb.exe'
$app = Join-Path $root 'outputs/thor-sms4/Thor-DS-Reader.apk'
$test = Join-Path $PSScriptRoot 'build/Carthor-UI-Test.apk'
$card1Path = '/sdcard/Documents/CARTHOR/3DS/Saves'
if ($Card1Sha256 -and $Expected -ne '3ds') { throw 'A Card1 checksum requires -Expected 3ds.' }
if ($Serial -match ':\d+$') { & $adb connect $Serial }
try { $state = & $adb -s $Serial get-state 2>$null }
catch { throw "The Thor is unavailable over ADB at $Serial." }
if ($state -ne 'device') { throw 'The Thor is unavailable over ADB.' }
& $adb -s $Serial install -r $app
& $adb -s $Serial install -r $test
$instrument = @('-s', $Serial, 'shell', 'am', 'instrument', '-w', '-e', 'display', "$Display",
    '-e', 'expected', $Expected)
if ($Card1Sha256) {
    $before = @(& $adb -s $Serial shell ls -1 $card1Path)
    $instrument += @('-e', 'verifyCard1', 'true')
}
$result = & $adb @instrument 'com.kouzex.carthorsmoke/.NativeSmoke'
$result
$expectedPass = if ($Card1Sha256) { 'PASS: Physical Card1 backup published and export state survived recreation.' } else { 'PASS: DS save actions initially enabled,*' }
if (!($result | Where-Object { $_ -like $expectedPass })) {
    throw 'CARTHOR UI verification did not pass.'
}
if ($Card1Sha256) {
    $newSaves = @(& $adb -s $Serial shell ls -1 $card1Path | Where-Object {
        $_ -match '^Card1 \([A-F0-9]{8}\) [0-9 -]+\.sav$' -and $_ -notin $before
    })
    if ($newSaves.Count -ne 1) { throw 'Expected one newly published Card1 backup.' }
    $digest = & $adb -s $Serial shell "sha256sum '$card1Path/$($newSaves[0])'"
    if (($digest -split '\s+', 2)[0] -ne $Card1Sha256) { throw 'The new Card1 backup checksum differs.' }
    $digest
}
