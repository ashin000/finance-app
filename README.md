# Pay Voice AI

Flutter app with GitHub Actions for Android release builds and Firebase Hosting.

## Transaction detection

`android/app/src/main/kotlin/com/payvoice/ai/finance/TransactionParser.kt` decides whether a
notification is a real bank credit/debit. It is pure Kotlin (no Android imports) so the rules
can be unit tested on the JVM:

```
cd android && ./gradlew :app:testDebugUnitTest
```

A notification is only recorded when all of these hold:

- the source app is a known UPI/bank app, or the system SMS app;
- for SMS, the sender is a DLT/TRAI header (`AX-HDFCBK`, `VM-SBIINB-S`) or names a bank -
  phone numbers and contact names are rejected outright;
- for SMS, the body identifies an account **and** carries a reference/UTR;
- the text has a completed credit/debit verb (not "failed", "requested", "will be credited");
- an amount can be tied to that verb, and it is not a balance, OTP, reference number, masked
  account/card digit group, date, phone number or reward-point count;
- outside first-party app notifications the amount carries `Rs.`/`INR`/`₹`.

Repeat announcements of the same payment (bank SMS plus UPI app push, or an updated
notification being re-posted) are collapsed inside a two-minute window.

## Daily spend limit

`AiAdvisor` (`lib/features/insights/ai_advisor.dart`) derives a suggested daily limit from the
ledger - the tighter of "what income allows after a 20% savings target and fixed bills" and
"slightly under the current habit" - and turns the ledger into plain-language suggestions.
The limit is mirrored to the native listener, which raises a "limit exceeded" notification and
voice alert the moment a payment crosses it, even with the app closed.

## GitHub Actions deployment

The workflow in `.github/workflows/deploy.yml` runs on pushes to `main` or `master`,
and can also be started manually from the Actions tab. It runs the Flutter tests,
builds an Android APK and App Bundle, uploads both as a workflow artifact, and
deploys the Flutter web build to Firebase Hosting for project `voiceai-3338c`.

### Firebase Hosting setup

Add a GitHub Actions repository secret named `FIREBASE_SERVICE_ACCOUNT`. Its value
must be the JSON key for a Google Cloud service account with permission to deploy
to Firebase Hosting (the Firebase Hosting Admin role is sufficient for the deploy).
Then push to `main`/`master`, or run **Build and deploy** manually in GitHub Actions.
The deployed URL is shown in the deployment job output.

### Android signing (for Play Store releases)

Android artifacts are built even when signing secrets are absent; in that case the
existing Gradle configuration falls back to the debug signing key. That output is
useful for testing, but is not suitable for publishing to Google Play. To sign with
your upload keystore, add these repository secrets:

- `ANDROID_KEYSTORE_BASE64`: Base64-encoded keystore file.
- `ANDROID_KEY_ALIAS`: Keystore alias.
- `ANDROID_KEY_PASSWORD`: Key password.
- `ANDROID_STORE_PASSWORD`: Keystore password.

With these secrets configured, the workflow signs the APK and App Bundle using
that keystore. Keep the keystore and its passwords private; do not commit them.

## Run locally

Install the Flutter SDK, then run `flutter pub get` followed by `flutter run`.
To run tests, use `flutter test`.
