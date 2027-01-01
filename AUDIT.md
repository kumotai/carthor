# CARTHOR 0.144 on the AYN Thor

Installed the signed 0.144 APK and tested the Japanese DS cartridge TQAJ (header PKCH12J, revision 0) over SMS4. The retry completed and CARTHOR showed the catalog mismatch warning. After selecting Continue anyway, CARTHOR archived the 128 MiB image under DS/Games with Catalog mismatch in its filename. Its SHA-1 was 894233468a55596598dc5500ca69170df59e164e, matching earlier reads. The bundled catalog lists c59d2958ae5f4bdfb6cf0b8d613bc3ecc5435bd4.

CARTHOR launched melonDS Beta 1.10.0 GH. The game reached the profile selection screen and responded to touch. Profile creation stopped at an in-game save-write error. melonDS logged unknown EEPROM save command 0A, and the 262,144-byte working save still matched the archived save. This run verified boot and touch input. Gameplay remains blocked at profile creation. The SMS4 test was read-only.

# CARTHOR 0.134

Back up DS Game + Save verifies and backs up the game and then archives the matching cartridge save. It leaves the working emulator save alone. Back up DS Save remains available. The host suite passed. The Thor UI test exercised both buttons with the SMS4 disconnected and verified the reconnect message and retry state. Physical combined backup is pending.

# CARTHOR 0.133 DS read recovery

Back up DS game and the first-time Play DS Cartridge path check a fresh read against the catalog. A checksum mismatch triggers one complete reread, limited to 512-byte transfers. Recovery uses the second read and uses CRC32 to locate candidate bit flips. The full catalog SHA-1, image length, game code and revision must pass before publishing. A clean retry skips recovery. The catalog now has CRC32 values for all 7,311 existing SHA-1 rows.

The host suite passed. Replay of captured physical reads recovered Ratatouille UK (ALWU) and Time Ace USA (AE3E) through the same production verification routine. Tests covered a clean first read, cartridge and revision changes between reads, clean retry, one-bit recovery, a misleading CRC with the wrong SHA-1, multiple bit errors, and a catalog without CRC32. The packaged APK was installed on the AYN Thor and the installed SHA-256 matched 9be7bc1e90fd120dc8ac881896324dbc6004105bffa50ed3729888038dfef54e. A physical 64 MiB Time Ace backup through Back up DS Game succeeded on its first read. The published SHA-1 matched c5a18d11ea6e057c705cd74a9274b5ee23b70d1f. Play DS Cartridge then opened the game and matching working save in melonDS. The live run exercised the clean fast path. Recovery and second-read behavior were exercised with the recorded physical captures.

The following report records the previous audit, on 0.131.

# CARTHOR 0.131 verification on the AYN Thor

## Physical cartridge and normal Android actions

The installed build identified the Japanese SoulSilver cartridge as IPGJ. On December 10, 2026, Write DS save to cart accepted a file differing from the original by one byte, completed the write, and reported successful verification. A fresh SMS4 session read the entire 524,288-byte cartridge save. The same button then restored the original backup. Another fresh session read every byte again.

| Read | SHA-256 |
| --- | --- |
| Before the write | 0b700fa985e66b297d7cc7fa2556c5a9ae660bd5a700c0702f3473dd2a9edae6 |
| Changed save | aebd280bfed09e35fd7a9e34eca09429c97259c537b52a40b2488662a51a8b62 |
| After restoring the original | 0b700fa985e66b297d7cc7fa2556c5a9ae660bd5a700c0702f3473dd2a9edae6 |

Play DS Cartridge launched the existing catalog-verified library copy. The test cleared the previous save-access observation and required melonDS to reopen the working save for the expected title. The emulator reported game code IPGJ. The fresh 128 MiB dump was verified on 0.129. The 0.131 run exercised the cached-game path.

## Reader failures and simulated hardware

The earlier SoulSilver failure included two identical all-zero reads. The new read path verifies SoulSilver and HeartGold data using game-data and PC-storage checksums. Write eligibility on the recovery path also requires a repeatable M45PE40 identification and a verified read timing. Ordinary DS serial saves and streamed NAND backups reject an entirely zero response. Card1 already rejects a non-erased image with identical halves. All-FF can represent a genuinely erased chip, so support for blank saves remains profile-specific. A common raw file length cannot identify the game that produced every possible save.

The host suite passed 274 DS save simulation checks. It also passed catalog and development-image verification, Art Academy format conversion, conflict handling, NAND backup and candidate write failure tests, and 3DS Card1 backup, restore and rollback cases. Detailed output is in the included verification logs.

## Android UI and 3DS

On the Thor the DS, 3DS and storage action ordering passed. An invalid full-size boot file was rejected and the previously installed boot file was preserved. The Android native converter rebuilt the expected edited Azahar fixture byte-for-byte, skipped unchanged data and rejected incorrect cartridge IDs and a mismatched game image. These checks exercised the installed converter using fixtures.

## Hardware coverage pending

SoulSilver was the only physical cartridge tested on 0.131. The other previously tested DS and 3DS cartridges retain evidence from earlier builds. Testing a physical 3DS backup, conversion and write-back on 0.131 requires another cartridge. Physical qualification for the outstanding 128 KiB EEPROM and SPI flash, 1 MiB SPI flash and NAND profiles awaits the corresponding chips. Candidate writes stay subject to their individual qualification checks. The Tak development cartridge remains read-only.

## Deliverable

Installed APK SHA-256 is 222d7fe4db1369d81f1db93d80e88fa743271244a3c2fc6f0b0b40ea1b15f47c. The APK inside the project ZIP has the same hash. The included host test scripts reference game and save fixtures held separately from the distributable project.
