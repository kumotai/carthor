# CARTHOR DS 0.134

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
