Filmko 2.5.5-fb. Build: set sdk.dir in local.properties, run gradle assembleRelease.
Signing: set env KEYSTORE_PATH, KEYSTORE_PASSWORD, KEY_ALIAS(filmko), KEY_PASSWORD. Keystore is NOT in this repo (kept in the owner's vault).
app/google-services.json = filmko-main (client config, included). filmko-alt is a built-in alternate in DbSwitch.kt.
CI workflow stored as ci/android.yml.txt (the GitHub token lacks workflow scope); move it to .github/workflows/android.yml to enable.
