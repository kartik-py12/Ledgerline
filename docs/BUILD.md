# Building Ledgerline

One Gradle build for the Kotlin side (`:shared`, `:ui`, `:desktopPreview`, `:hubclient`, `:wearPreview`,
`:androidApp`, `:capture`, `:wear`, plus the local check modules `:androidCheck` and `:appCheck`), plus two Node packages (`server/`, `hub-worker/`) with their own `package.json`.

## TL;DR

```bash
# Anywhere with JDK 17+ (tested with JDK 21) and Maven Central. No Android SDK needed.
./gradlew :shared:desktopTest :ui:desktopTest :hubclient:test :desktopPreview:renderScreens
#   -> unit tests on the JVM, and docs/screenshots/phone/<id>.png for every PreviewCatalog screen

# Here (no Google Maven), after scripts/make-local-sdk.sh: everything that runs without the Android SDK
./gradlew -Pledgerline.android=false --max-workers=2 :shared:desktopTest :ui:desktopTest :hubclient:test \
  :appCheck:test :wearPreview:test :androidCheck:compileKotlin :androidCheck:test :desktopPreview:renderScreens :wearPreview:renderWatchScreens
./gradlew -Pledgerline.android=false :appCheck:skippedFiles   # androidApp files only CI compiles

# Where the Android SDK and Google Maven are reachable (a laptop with Android Studio, or CI):
./gradlew :androidApp:assembleDebug :wear:assembleDebug testDebugUnitTest
#   -> androidApp/build/outputs/apk/debug/androidApp-debug.apk   (app.ledgerline)
#   -> wear/build/outputs/apk/debug/wear-debug.apk               (also app.ledgerline: same id + key for the Data Layer)

./gradlew ledgerlineInfo     # prints whether the Android modules are ON in this build
./gradlew --stop             # please stop your daemon when done (shared machine)
```

## The Android switch

`settings.gradle.kts` decides once per build whether Android is ON:

| How | Result |
| --- | --- |
| `-Pledgerline.android=true` / `false` (or `ORG_GRADLE_PROJECT_ledgerline.android`) | wins |
| otherwise: `ANDROID_HOME`/`ANDROID_SDK_ROOT` points at a directory, or `local.properties` has `sdk.dir=` | ON |
| otherwise | OFF |

**OFF**: `:androidApp`, `:capture`, `:wear` are not included; `:shared` and `:ui` build only their
`desktop` (JVM) target; the Android Gradle plugin is never put on the classpath; Google Maven is never
contacted. Everything resolves from Maven Central plus the committed AndroidX shim (below).

**ON**: AGP joins the root buildscript classpath, Google Maven is added (content-filtered to
`androidx.*`, `com.android.*`, `com.google.android.*`), `:shared`/`:ui` get an Android target via
`gradle/android-kmp-target.gradle`, and the three Android modules are included.

Module scripts apply plugins by id without versions because every plugin lives on the root
buildscript classpath (one classloader for KGP and AGP, and AGP can be left off entirely).

## Versions (checked 2026-12-28)

| Thing | Version | Notes |
| --- | --- | --- |
| Gradle (wrapper) | 9.8.2 | Kotlin 2.5.0 is "fully compatible" up to 9.8.1; 9.8.2 is a patch release |
| JDK | 17+ (21 used) | AGP 9.5 needs 17; Android code targets Java 17 bytecode |
| Kotlin | 2.5.0 | KMP, serialization and Compose compiler plugins |
| Android Gradle plugin | 9.5.3 | latest stable; needs Gradle ≥ 9.6; max compileSdk 37 |
| Compose Multiplatform | **1.6.11 (pinned)** | see "Why Compose Multiplatform 1.6.11" |
| kotlinx-coroutines / serialization / datetime | 1.11.0 / 1.13.0 / 0.9.1 | Maven Central latest stable |
| SQLDelight | 2.4.1 | `LedgerDb`, package `app.ledgerline.db`, `shared/src/commonMain/sqldelight` |
| SQLCipher for Android | 4.22.0 | `net.zetetic:sqlcipher-android` (Maven Central); the app opens `ledger.db` through `SupportOpenHelperFactory` |
| Ktor client | 3.6.3 | sharing-server client in `:shared` commonMain; engine from the app (`ktor-client-android`), `ktor-client-mock` in tests |
| OkHttp (+ mockwebserver3) | 5.5.1 | hub WebSocket in `:hubclient` (needs compileSdk 37, which we have) |
| Credential Manager / googleid / play-services-auth | 1.5.0 / 1.1.1 / 21.3.0 | Google sign-in for sharing, Gmail read-only authorisation; Google Maven only, so not resolved here (first resolved on CI) |
| compileSdk / targetSdk / minSdk | 37 / 36 / 26 (watch 30) | |
| AndroidX | activity 1.13.1, core 1.20.0, work 2.12.0, lifecycle 2.11.1, sqlite 2.7.1 | from the AndroidX release pages |
| Wear OS | compose 1.7.2, tiles 1.6.2, protolayout 1.4.2, watchface(complications) 1.3.0, ongoing 1.1.1 | |
| Play services wearable | 19.0.0 | |

All versions live in `gradle/libs.versions.toml`. Google Maven is unreachable from the build sandbox,
so the AGP/AndroidX numbers were checked on developer.android.com release pages, not by resolution;
CI is the first place they resolve.

## Why an AndroidX shim

Compose Multiplatform's **desktop** jars depend on a few AndroidX libraries (annotation, collection,
lifecycle-common/runtime/viewmodel, arch core-common) that are published **only on Google Maven**
(`dl.google.com`). In the build sandbox that host is blocked (`maven.google.com` only redirects to
it), so even the desktop build could not resolve.

`scripts/build-androidx-shim.sh` compiles the JVM flavour of exactly those libraries from AOSP
source (Apache-2.0) at pinned `androidx-main` commits and writes a tiny Maven repo to
`tools/androidx-shim/repo/` (committed, ~1.3 MB, so nobody has to run the script):

* annotation + collection from `34b6584` (2026-12-28): compiles cleanly with Kotlin 2.5; AndroidX
  keeps these binary compatible across 1.x.
* lifecycle + arch core-common from `f7a1379` (2024-05-20): lifecycle 2.8.0, which CMP 1.6.11 was
  built against (newer lifecycle drags in tracing/savedstate). One two-line patch makes the 2024
  `LifecycleRegistry` expect class acceptable to the K2 compiler.

`settings.gradle.kts` uses the shim **only when Android is OFF**: an `exclusiveContent` repository
for the groups `androidx.annotation`, `androidx.collection`, `androidx.lifecycle`,
`androidx.arch.core`, and a resolution rule that pins every request in those groups to version
`ledgerline-shim-1`. With Android ON (CI, a laptop) the real artifacts come from Google Maven and the
shim is ignored. Rebuild the shim with `scripts/build-androidx-shim.sh` (needs `github.com`).

## Why Compose Multiplatform 1.6.11

CMP 1.6.11 is the newest release whose desktop dependency graph needs nothing from Google Maven
beyond the shimmed libraries above. From 1.7 on, desktop artifacts depend on the AndroidX Compose
runtime itself (and later savedstate, navigation-event, ...), which cannot reasonably be rebuilt from
source. Consequences for UI code:

* Material 3 API level is that of CMP 1.6 (material3 ~1.2). Custom components are encouraged anyway
  (the design is bespoke).
* No Compose Multiplatform resources (`Res.*`): CMP 1.6.11's resources Gradle wiring predates AGP 9
  and breaks the Android build, so :ui does not apply the `org.jetbrains.compose` plugin. Fonts live
  once in `ui/fonts/res/font` and load through `ledgerFont(LedgerFontFile, weight)`: `R.font.*` on
  Android, the classpath on desktop. Add a font by dropping the file there and adding its enum entry
  (`LedgerFontFileTest` checks the two match).
* Use `org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose` (catalog
  `androidx-lifecycle-runtime-compose-jb`); `lifecycle-viewmodel-compose` is not available on desktop
  here (its desktop graph needs AndroidX savedstate). Plain state holders are fine.
* On Android, Gradle may upgrade the androidx.compose artifacts that CMP maps to (for example via
  activity-compose); that is binary compatible.

To move to a newer CMP later, build on a machine with Google Maven, bump `compose-multiplatform` in
the catalog, and delete the shim wiring.

## Android setup (AGP 9)

`:shared` and `:ui` use the classic `com.android.library` + `kotlin { androidTarget() }` setup, which
CMP 1.6.11 resources require. AGP 9 no longer allows that by default, so `gradle.properties` sets
the official opt-outs `android.builtInKotlin=false` and `android.newDsl=false` (valid until AGP 10).
Consequently `:androidApp`, `:capture` and `:wear` apply `org.jetbrains.kotlin.android` explicitly.

The Android target lives in `gradle/android-kmp-target.gradle` (Groovy on purpose: it is resolved
dynamically, so `shared/build.gradle.kts` and `ui/build.gradle.kts` compile without AGP present).

Signing: both apps use `keystore/ledgerline-debug.keystore` for debug builds (see
`keystore/README.md`). The Wear Data Layer only connects apps signed with the same certificate, so
this makes a phone APK and a watch APK from different machines pair. No release signing is
configured; the owner adds a private key outside git.

## Android without Google Maven (this sandbox)

What works and what does not, exactly:

| Step | Status here | Why |
| --- | --- | --- |
| `:shared`, `:ui` desktop compile + tests, screenshots | works | Maven Central + shim |
| Configure with Android ON (`-Pledgerline.android=true`) | fails at buildscript classpath | `com.android.tools.build:gradle:9.5.3` is only on Google Maven: `dl.google.com` answers 403 through the proxy, and Maven Central has no AGP |
| aapt2, d8, androidx/Wear/Play-services libraries | unavailable | all Google Maven only |
| `assembleDebug` for `:androidApp` / `:wear` | impossible locally | needs AGP; runs on CI |
| Kotlin compile of framework-only Android code | works via `:androidCheck` (below) | android.jar from Maven Central |

Third-party mirrors of Google Maven were deliberately not used.

### `:androidCheck` and `:appCheck` (local type-checks for `capture/` and `androidApp/`)

```bash
scripts/make-local-sdk.sh            # once: ~230 MB download of org.robolectric:android-all (API 37)
./gradlew :androidCheck:compileKotlin
./gradlew :androidCheck:test         # capture/src/test (pure JVM: processor, health buffer, Gmail sync)
./gradlew :androidCheck:skippedFiles # files not checked because they import androidx/com.google
```

`make-local-sdk.sh` builds `build-local-sdk/platforms/android-37/android.jar` from Robolectric's
`android-all` (real framework classes). When that jar exists and Android is OFF, settings includes
`tools/android-check` as `:androidCheck`, which compiles `capture/src/main/kotlin` with plain
kotlin-jvm against `android.jar` + `:shared`. It catches type errors in AccessibilityService,
NotificationListenerService and TileService code. Limits: files importing `androidx.*`/`com.google.*`
are skipped, and so is any file that imports a skipped file's class (BootReceiver uses GmailSyncWorker);
`R` references fail; `android-all` contains hidden APIs, so CI is the final word. `:androidCheck:test`
also runs `capture/src/test` (fakes for the store, the sink and the Gmail API), which CI's Android job
runs again in `testDebugUnitTest`.

`:appCheck` (`tools/app-check`) does the same for `androidApp/src/main/kotlin` against `android.jar`,
`:shared`, `:ui`, `:hubclient` and `:androidCheck`'s capture classes, and also **runs `androidApp/src/test`**
(pure-JVM tests of the ledger writer, replica minimisation, the watch contract on the phone side, the
UI repository with real presenters, split-this and settle-up against a fake sharing server, payment
notifications, held asks, and `EndToEndTest`: SMS + bank email through parsers, ledger, UI, watch DTOs
and the Mac replica checked against the hub worker's own rules read from `hub-worker/src`; CI runs the
same tests in `testDebugUnitTest`). `androidx.compose.*` imports are checked
against Compose Multiplatform's desktop jars (same packages), so the shell UI is type-checked too.
Files that need Google-Maven-only libraries (Activity, WorkManager, SQLCipher's androidx.sqlite glue,
Play services, Credential Manager) are CI-only; `./gradlew :appCheck:skippedFiles` lists them.
Both modules compute their skip lists at configuration time (configuration-cache safe).
The script deliberately does not write `local.properties` (that would switch Android ON and break
the build here).

## CI (`.github/workflows/ci.yml`)

* **jvm**: JDK 21, Gradle cache, the local `android.jar` (`scripts/make-local-sdk.sh`, cached), then
  `-Pledgerline.android=false :shared:desktopTest :ui:desktopTest :hubclient:test :appCheck:test
  :androidCheck:compileKotlin :androidCheck:test :wearPreview:test :wearPreview:androidFrameworkCheck
  :desktopPreview:renderScreens :wearPreview:renderWatchScreens`; uploads `docs/screenshots/phone/*.png`,
  `docs/screenshots/watch/*.png` and test reports.
* **android**: JDK 21, `android-actions/setup-android`, installs `platforms;android-37` and
  build-tools 36.0.0, then `-Pledgerline.android=true :androidApp:assembleDebug :wear:assembleDebug
  testDebugUnitTest :hubclient:test`; uploads both APKs (`ledgerline-phone-debug`, `ledgerline-wear-debug`).
  The optional build switches below come from repository *variables* of the same names.
* **server**: Node 22, `npm ci && npm run lint && npm test` in `server/` (PGlite, no database service;
  the server's tests also run the Kotlin split vectors from `docs/vectors/splits.json`).
* **hub-worker**: Node 22 (≥ 22.13 for the worker), `npm ci && npm test` in `hub-worker/`.
  Both Node jobs skip themselves until their folder has a `package.json`.

## App build switches (never committed)

| Gradle property / env var | Effect when set | When empty (default) |
| --- | --- | --- |
| `ledgerline.sharingBaseUrl` / `LEDGERLINE_SHARING_BASE_URL` | https URL of the sharing server | sharing hidden |
| `ledgerline.googleServerClientId` / `LEDGERLINE_GOOGLE_SERVER_CLIENT_ID` | OAuth *web* client id: Google sign-in for sharing and the Gmail read-only switch | Gmail capture and sharing sign-in off |

Both become `BuildConfig` fields of `:androidApp`. Gmail authorisation also needs an Android OAuth
client (package `app.ledgerline` + the signing certificate's SHA-1) in the same Google Cloud project;
that is the owner's step.

## `:hubclient` (Ledgerline <-> Wristline hub)

Pure Kotlin/JVM, always built. `app.ledgerline.hub.protocol` is the Wristline protocol library
vendored under MIT (see `hubclient/NOTICE.md`: source commit, the one added parameter, how to update);
`testvectors/vectors.json` are Wristline's Node-computed vectors and must keep passing. On top of it:
`LedgerlineHubClient` (QR pairing, `hub.hello` negotiation, LAN first via mDNS, relay only when the
owner allows it, asks, insights, what-if answers, off switch, unpair/revoke), the minimised replica
DTOs and sync engine (`replica/`), and the section 10 state machine (`HubState.kt`). It does not
depend on `:shared` (a JVM module next to the app's Android variant of `:shared` would duplicate
classes); the app maps its ledger to the replica DTOs (`androidApp/.../logic/ReplicaMapper.kt`).
Tests drive a fake hub over a real WebSocket (`FakeHub.kt`).

## Where builders put code

| Area | Path |
| --- | --- |
| domain | `shared/src/commonMain/kotlin/app/ledgerline/core` |
| parsers | `shared/src/commonMain/kotlin/app/ledgerline/parse` |
| sync DTOs | `shared/src/commonMain/kotlin/app/ledgerline/sync` |
| tests | `shared/src/commonTest` (run with `:shared:desktopTest`) |
| schema | `shared/src/commonMain/sqldelight/app/ledgerline/db/*.sq` (replace `Meta.sq` freely) |
| phone UI | `ui/src/commonMain`; register screens in `PreviewCatalog` to get a PNG |
| capture services | `capture/src/main` |
| watch | `wear/src/main` |
| phone app wiring | `androidApp/src/main` (pure logic in `.../android/logic` and `.../android/watch`; framework-only Android in `.../android/system`) |
| sharing-server client | `shared/src/commonMain/kotlin/app/ledgerline/net` (tests in `shared/src/desktopTest`) |
| hub client | `hubclient/` |

Machine etiquette: `org.gradle.jvmargs=-Xmx1536m`, Kotlin daemon `-Xmx1536m`, one daemon each; use
`--max-workers=2` if Maven Central starts answering 429 (it rate-limits when many builds resolve at
once; just re-run).

## How the phone app is put together

* `MainActivity` hosts the shared UI, `:ui`'s `LedgerlineApp(repository, platform, reducedMotion, navigator)`,
  and forwards system back to the `Navigator` (the Ask sheet closes first).
* `logic/AppLedgerRepository` is the UI's `LedgerRepository`: an immutable snapshot of the ledger re-read
  on the writer thread after every write burst (writes queue on `LedgerWriter`), the hub state and
  insights through `logic/HubBridge`, the capture switch and health, and sharing through
  `logic/SharingBridge` ("Split this" = `net.ShareTransaction` + `net.SharingOutbox`).
* `system/AndroidPlatform` is the UI's `Platform` (UPI chooser, share, copy, settings, the add-tile
  prompt, TextToSpeech, the on-device SpeechRecognizer).
* `logic/HubBridge` is the only mapping between the three spellings of the 19 hub states (hubclient
  `HubUiState`, ui `HubState`, watch `sync.HubState`); a test checks it is total and keeps the wire names.
* The watch contract (`wear/CONTRACT.md`) is implemented on `app.ledgerline.sync` only:
  `watch/WatchLogic.kt` (payloads + message handler, pure) and `watch/DataLayer.kt` (Play services glue).
* New captured payments post the notification of `sync.PaymentNotificationContract` (`system/PaymentNotifier`),
  which Wear OS bridges to the watch with Category / Split / Not mine.
