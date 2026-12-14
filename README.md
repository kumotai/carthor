# CARTHOR DS for AYN Thor

CARTHOR is an Android app that reads physical DS cartridges on the AYN Thor using a Neo SMS4 USB cartridge reader. Use it to back up your DS games and saves, play your backups in melonDS, or write a save back to a supported cartridge.

## How to read DS cartridges on an AYN Thor

**Required hardware:** A Neo SMS4 USB cartridge reader and a USB data cable or adapter to connect it to your AYN Thor.

![Yellow Neo SMS4 USB cartridge reader with its DS cartridge slot visible](https://i0.wp.com/www.neoflash.com/download/SMS/SMS4_01.JPG?zoom=1.5&resize=600%2C386)

[Product photo from NeoFlash](https://www.neoflash.com/go/index.php/2010/12/06/neo-sms4-in-stock-now/)

1. Download the APK from the [latest CARTHOR release](https://github.com/kumotai/carthor/releases/latest) and install it on your Thor.
2. Insert your DS cartridge into the Neo SMS4. Connect the reader to the Thor with a USB data cable or adapter, then grant CARTHOR USB access if prompted.
3. Tap **Set up library** and choose or create a `CARTHOR` folder in **Documents**. The cartridge name should appear at the top once the reader detects it.
4. Tap **Back up DS game + save** to copy both to the Thor. For gameplay, install melonDS and tap **Play DS cartridge**. CARTHOR uses the existing game backup or makes one if needed, then launches it in melonDS.

With the library in Documents, game backups (`.nds`) go to `Documents/CARTHOR/DS/Games` and timestamped save backups (`.sav`) go to `Documents/CARTHOR/DS/Saves`. Use **Back up DS save** to copy just the save, or **Write DS save to cart** to transfer a compatible save back to a supported cartridge.

CARTHOR-0.134.apk is the signed release build. It includes the application license and bundled third-party notices.

## Rebuild on Windows

Use PowerShell 7, JDK 23, Android SDK Platform 35 and Android Build Tools 35. Set JAVA_HOME to your JDK directory. From this extracted folder run:

    ./Build.ps1 -BuildTools "$env:ANDROID_HOME/build-tools/35.0.0" -AndroidJar "$env:ANDROID_HOME/platforms/android-35/android.jar"

The script builds the Java app from source, packages the included ARM64 native library and signs outputs/thor-sms4/Thor-DS-Reader.apk with a locally generated development key. Android requires the original signing key to update the installed copy in place with a self-built APK.

To compile the native converter too, install Rust stable, add the aarch64-linux-android Rust target, set ANDROID_NDK_HOME to Android NDK r27d, and append -RebuildNative. Cargo fetches the versions in Cargo.lock.

## Project layout

work/thor-apk contains the native Android UI, SMS4 driver, library provider, emulator integration, JNI bridge, resources and tests. work/save3ds-upstream contains the modified Rust converter and its licenses. The SMS4 save capacity data and upstream notices are under work/nabu-sms4. The original workspace build and test scripts are included for reference. Hardware-based regression tests reference separately held game images and personal save fixtures. Game images, personal saves, console boot files and private signing keys are excluded.

## License and upstream credits

The original CARTHOR source is distributed under the GNU General Public License v3.0. See [LICENSE](LICENSE). Bundled third-party material is accompanied by its upstream notices.

- [nabu.tools](https://github.com/pathawks/nabu.tools) supplies the SMS4 EEPROM capacity data. See its [GPLv3 license](work/nabu-sms4/LICENSE) and [third-party notices](work/nabu-sms4/THIRD-PARTY-LICENSES).
- [save3ds](https://github.com/wwylele/save3ds) supplies the 3DS save converter. This project includes a modified version with a legacy cartridge save feature and an Android JNI wrapper. See the upstream [MIT license](work/save3ds-upstream/LICENSE-MIT) and [Apache 2.0 license](work/save3ds-upstream/LICENSE-APACHE).
