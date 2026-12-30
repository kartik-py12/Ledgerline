# Local setup log

Running log of setting Ledgerline up on the owner's Mac, phone and watch. Newest step last.

## 1. Set up (30 Dec 2026): done
- Cloned all branches; worked from `feat/final`.
- Used JDK 17, the existing command-line Android SDK, Node 22 and adb. Installed only Android platform 37.0.
- Android Studio, JDK 21 and a local Postgres are not needed (server tests run on in-memory PGlite).

## 2. Build and test (30 Dec 2026): done, all green
| Part | Result |
|---|---|
| Gradle unit tests, Android SDK on | 1,221 passed, 0 failed |
| `:wearPreview:test` | 68 passed, 0 failed |
| `:androidApp:assembleDebug`, `:wear:assembleDebug` | both APKs built, same id `app.ledgerline`, same signing key |
| `server` tests | 172 of 172 |
| `hub-worker` tests | 92 of 92 |

Not run: the SDK-off extras (`:appCheck`, `:androidCheck`, screenshot rendering).

## 3. Icons (30 Dec 2026): done, not yet seen on a device
- The phone APK had no launcher icon. PR #11 adds one mark for every surface.

## 4. Mac hub (30 Dec 2026): hub running, worker added
- Hub built from the top of the Wristline stack (`hub/private-sessions`) and started; LAN only, relay off.
- The Ledgerline worker is registered. It still needs the owner's Claude token.

## 5. Phone and watch: waiting for the owner
- Install both APKs, onboarding, one small real payment, pause tile, watch tile, Gmail sign-in, Mac pairing.
