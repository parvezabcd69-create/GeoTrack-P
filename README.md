# GeoTrack-P 1.0.0 prototype
Unbuilt starter source. Android Kotlin, JDK 17, SDK 35. Upload the contents (including .github) to a GitHub repository and run Build Android prototype. No Gradle wrapper is included; CI installs Gradle. Implemented: gradient dashboard with selected logo, profile name/photo, language/theme settings, About, last-known own location with timestamp and explicit share confirmation, static coordinate import (one saved point). No remote tracking, Firebase, OTP, multi-person map, AI, smartwatch, SOS, reports or other advanced modules yet. No background location collection. Test permissions, localization, photo persistence, coordinates and layout on actual Android before release. Not a production release. Next: consent-based invitations, authenticated backend, revocable sharing and multi-person map; then hardware integrations and other approved modules.

## Firebase integration

The prototype source is tracked at the repository root. The original ZIP remains
available as a historical snapshot. The Android application ID is
`com.parvez.geotrackp`.

An authorized Firebase operator can retrieve the Android configuration using the CLI.
Run the following from the repository root after signing in to Firebase:

```sh
umask 077
npx -y firebase-tools@latest apps:sdkconfig ANDROID   1:642378100731:android:1051fe4f3d8eb9f84a655e   --project geo-track---p --out app/google-services.json
```

Use the file as the GitHub Actions secret `FIREBASE_ANDROID_CONFIG`. The build
validates the expected project, package and Firebase app ID. Builds without the
secret still run the prototype features and show a configuration message for
cloud features. CI uploads a debug APK and prints its public signing certificate
fingerprints. For a stable signing identity across builds, use a dedicated test
keystore and set these GitHub Actions secrets:

- `GEOTRACK_KEYSTORE_BASE64` (base64-encoded keystore)
- `GEOTRACK_KEYSTORE_PASSWORD`
- `GEOTRACK_KEY_ALIAS`
- `GEOTRACK_KEY_PASSWORD`

Without these secrets, the GitHub runner uses its own debug signing key. A
stable key lets Firebase recognize the same signing fingerprints across builds
and lets Android install those builds as updates.

In Firebase Authentication, configure the email/password, Google and phone
providers. Register the signing certificate SHA-1 and SHA-256 for the APK under
test, then refresh the Android configuration. Use Firebase fictional phone
numbers for tests. Real SMS may require billing. For Realtime Database, refresh
the Android configuration after creating the database so it includes its URL.

Review the existing project's database rules before deploying the two rules files.
The rules here define the complete Firestore and Realtime Database policy for this
app. Profile thumbnails use private Firestore records and do not require a
Cloud Storage bucket. In a fresh Firebase test project, deploy just the rules with:

```sh
npx -y firebase-tools@latest deploy --only firestore:rules,database --project YOUR_TEST_PROJECT_ID
```

### Live sharing

Exchange sharing IDs directly. The viewer grants consent for the identified
sharer, then the sharer chooses the permitted viewer IDs. No public lookup is
available. The app supports up to ten viewers in a foreground-only session.
Sessions expire on the database server. Closing the activity, losing the
database connection or stopping sharing ends updates. The viewer can revoke
their permission in the app. History requires a separate opt-in and keeps up to
100 recent points on the device. Geofencing checks the sharer's position
during an active sharing session and displays local entry and exit messages.

### SOS delivery

The app displays SOS alerts to authorized viewers watching live locations.
Android also registers an FCM device token for the signed-in account. The included
`sendSos` Cloud Function checks the active sharing record and the viewer's
consent before sending a short-lived, data-only message without coordinates.
It throttles repeated requests for the same pair. Set
`GEOTRACK_DATABASE_INSTANCE` and `GEOTRACK_DATABASE_FUNCTION_REGION` for the
existing Realtime Database. The viewer must allow Android notifications.
Deploying this relay on Cloud Functions requires a billing-enabled project and
explicit approval. The APK workflow neither deploys Firebase resources nor
changes billing.

### Verification

GitHub Actions checks the debug APK signature and launches the app in an
Android 35 emulator. To run the database rules tests locally without touching
production:

```sh
npm ci --prefix tests
npx -y firebase-tools@latest emulators:exec --only firestore,database   --project demo-geotrack-p "node --test tests/firebase-rules.cjs"
```
