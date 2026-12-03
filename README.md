# Filmko 2.5.8 (source)

Android app (Kotlin / Jetpack Compose) on Firebase (Firestore + Auth + FCM).

- applicationId com.filmko.app, versionCode 61, versionName 2.5.8.
- app/google-services.json = filmko-main (client config only). There is one database only (filmko-main); the built-in alternate and its automatic failover were removed from DbSwitch.kt.
- app/src/main/assets/*.yml are the GitHub Actions workflows the app installs into the owner's repos (fetch, enc, mirror_sync, publish_apk, storage_usage, bk_backup). firestore.rules is the Firestore rules file.
- No secrets in this repo: no keystore, no passwords, no GitHub/GitLab/HF/pCloud tokens, no service-account JSON. They live in the owner's vault and in Firestore secrets/* (admin-only by rules).
- Detailed guide (Arabic): the PDF delivered next to this zip.

Build: see README-BUILD.md.
