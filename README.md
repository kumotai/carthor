# CARTHOR for AYN Thor

CARTHOR is a native Android app for reading physical cartridges on the AYN Thor. Use a Neo SMS4 to back up DS games and saves, play them in melonDS, and work with saves on supported 3DS cartridges. Use a GeekSimon GBFlash to back up GB, GBC, and GBA games and saves, play them through RetroArch, or write a compatible save back to the cartridge.

## How to read DS cartridges on an AYN Thor

**Required hardware:** A Neo SMS4 USB cartridge reader and a USB-C to A cable or adapter to connect it to your AYN Thor.

The Neo SMS4 USB Cartridge adapter can be found on aliexpress.

![Yellow Neo SMS4 USB cartridge reader with its DS cartridge slot visible](https://i0.wp.com/www.neoflash.com/download/SMS/SMS4_01.JPG?resize=360%2C232)

*Product photo by NeoFlash.*

1. Download the APK from the [latest CARTHOR release](https://github.com/kumotai/carthor/releases/latest) and install it on your Thor.
2. Insert your DS cartridge into the Neo SMS4. Connect the reader to the Thor with a USB data cable or adapter, then grant CARTHOR USB access if prompted.
3. Tap **Set up library** and choose or create a `CARTHOR` folder in **Documents**. The cartridge name should appear at the top once the reader detects it.
4. Tap **Back up DS game + save** to copy both to the Thor. For gameplay, install melonDS and tap **Play DS cartridge**. CARTHOR uses the existing game backup or makes one if needed, then launches it in melonDS.

With the library in Documents, game backups (`.nds`) go to `Documents/CARTHOR/DS/Games` and timestamped save backups (`.sav`) go to `Documents/CARTHOR/DS/Saves`. Use **Back up DS save** to copy just the save, or **Write DS save to cart** to transfer a compatible save back to a supported cartridge.

The signed `CARTHOR-0.141.apk` release includes the application license and bundled third-party notices. The Readers panel shows each adapter’s connection status above a divider, with cartridge details and the last DS or GB game below.

## How to read GB, GBC, and GBA cartridges on an AYN Thor

**Required hardware for GB, GBC, and GBA:** A GeekSimon GBFlash USB cartridge reader and a USB-C data cable.

The GeekSimon GBFlash USB cartridge reader can be found on aliexpress.

![GeekSimon GBFlash USB cartridge reader](https://geekte.ch/cdn/shop/files/PXL_20260115_201106245-1.webp?v=1770245176&width=360)

*Product photo by Geek Tech.*

Connect the reader, insert a cartridge, and grant CARTHOR USB access when prompted. CARTHOR detects the cartridge family and shows the game in the Readers panel. In **GB / GBC / GBA**, use **Back up game + save**, **Back up save**, or **Write save to cart**. Write-back requires a compatible save and supported cartridge hardware. CARTHOR keeps a copy of the previous save and verifies the write.

Game backups and their matching working saves live in `CARTHOR/GB/Games`, `CARTHOR/GBC/Games`, or `CARTHOR/GBA/Games`. Timestamped cartridge saves go in the matching `Saves` folder.

In **GB / GBC / GBA**, **Play GB cartridge** supports all three cartridge families through RetroArch with the mGBA core installed. On the first launch, choose the directory where RetroArch keeps mGBA saves. If RetroArch sorts saves by core, choose the `mGBA` subfolder under its configured Saves directory. CARTHOR copies the matching save as a `.srm` on first launch. **Open last game backup** reopens the last backed-up game with its existing RetroArch save. To transfer progress to the cartridge, close the game in RetroArch and use **Write save to cart** to select the matching `.srm`.

For GB and GBC cartridges with a real-time clock, CARTHOR transfers the save RAM. RetroArch manages its clock data separately in a `.rtc` file.

CARTHOR probes at 3.3 V and requires three matching GB/GBC headers before using 5 V for a cartridge operation. Cartridge types with unrecognised headers or unsupported save hardware report an error. Keep the cartridge inserted until the operation ends.

With the USB cable connected, leave CARTHOR open and swap cartridges while the app is idle. The reader panel automatically updates to show the inserted cartridge.

## Rebuild on Windows

Use PowerShell 7, JDK 23, Android SDK Platform 35 and Android Build Tools 35. Set JAVA_HOME to your JDK directory. From this extracted folder run:

    ./Build.ps1 -BuildTools "$env:ANDROID_HOME/build-tools/35.0.0" -AndroidJar "$env:ANDROID_HOME/platforms/android-35/android.jar"

The script builds the Java app from source, packages the included ARM64 native library and signs outputs/thor-sms4/Thor-DS-Reader.apk with a locally generated development key. Android requires the original signing key to update the installed copy in place with a self-built APK.

To compile the native converter too, install Rust stable, add the aarch64-linux-android Rust target, set ANDROID_NDK_HOME to Android NDK r27d, and append -RebuildNative. Cargo fetches the versions in Cargo.lock.

## Project layout

`work/thor-apk` contains the native Android UI, SMS4 and GBFlash drivers, library provider, emulator integration, JNI bridge, resources, and tests. `work/save3ds-upstream` contains the modified Rust converter and its licenses. The SMS4 save capacity data and upstream notices are under `work/nabu-sms4`. Hardware-based regression tests use separately held game images and save fixtures. The project includes the source, catalogs, and licenses needed to build the app.

## License and upstream credits

The original CARTHOR source is distributed under the GNU General Public License v3.0. See [LICENSE](LICENSE). Bundled third-party material is accompanied by its upstream notices.

- [nabu.tools](https://github.com/pathawks/nabu.tools) supplies the SMS4 EEPROM capacity data. See its [GPLv3 license](work/nabu-sms4/LICENSE) and [third-party notices](work/nabu-sms4/THIRD-PARTY-LICENSES).
- [save3ds](https://github.com/wwylele/save3ds) supplies the 3DS save converter. This project includes a modified version with a legacy cartridge save feature and an Android JNI wrapper. See the upstream [MIT license](work/save3ds-upstream/LICENSE-MIT) and [Apache 2.0 license](work/save3ds-upstream/LICENSE-APACHE).
- [FlashGBX](https://github.com/Lesserkuma/FlashGBX) supplies the GBA cartridge catalog and documents the GBFlash protocol. See the [GBFlash notices](work/thor-apk/assets/gbflash-notices.txt) for the protocol and USB serial credits.
