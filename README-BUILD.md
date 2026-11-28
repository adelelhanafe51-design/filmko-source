Filmko 2.5.7-fb build
=====================
Toolchain: JDK 17, Android SDK 34 (build-tools 34.0.0), Gradle 8.9. Needs about 2 GB free RAM (stop any leftover Kotlin daemon first).

1. Create local.properties with: sdk.dir=/path/to/android-sdk
2. gradle --no-daemon assembleRelease     (output: app/build/outputs/apk/release/app-release.apk, unsigned)
3. zipalign -f 4 app-release.apk aligned.apk
4. Sign with apksigner using the keystore from the owner's vault (alias filmko, PKCS12). Pass the password through an environment variable, never on the command line:
   apksigner sign --ks filmko.jks --ks-key-alias filmko --ks-pass env:KP --key-pass env:KP --out filmko.apk aligned.apk
5. Verify: apksigner verify --print-certs filmko.apk  -> SHA-256 must start 59b4ce7c and end f117.

The keystore is NOT in this repo. Lose it and installed apps cannot be updated (users would need to uninstall first).
Gradle can also sign directly if you set env KEYSTORE_PATH, KEYSTORE_PASSWORD, KEY_ALIAS=filmko, KEY_PASSWORD.
