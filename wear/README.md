# Ledgerline for Wear OS (Galaxy Watch 7)

Watch app, tile, complication and Data Layer listener. Contract with the phone: [CONTRACT.md](CONTRACT.md).
Design: design.md §4 (watch). Fonts: OFL (licences in `licenses/`).

## Layout
| Path | What | Builds where |
|---|---|---|
| `src/main/kotlin/.../wear/logic` | Platform-free logic: formatting, Today ring model, bezel dial, offline quick-add queue, Ask/Afford state machines, list models, spoken quick-add parser, tile/complication models, `WatchStore` (cache, queue flush, replies) | JVM (`:wearPreview`) and Android |
| `src/main/kotlin/.../wear/face` | The screens' drawing code in plain Compose (foundation/ui only) | desktop preview and Android |
| `src/main/kotlin/.../wear/platform` | Framework-only helpers: AtomicFile cache, TextToSpeech, haptics, voice input intent | type-checked against android.jar |
| `src/main/kotlin/.../wear/{data,service,tile,complication,ui}` | Data Layer link + listener, ProtoLayout tile, complication source, Compose for Wear screens + navigation | CI only (needs Google Maven) |
| `src/test/kotlin` | Unit tests for `logic` | JVM (`:wearPreview:test`) and CI (`:wear:testDebugUnitTest`) |
| `preview/` | `:wearPreview`: compiles `logic` + `face` for the desktop; runs the tests; renders previews | JVM |

## Commands
```bash
./gradlew :wearPreview:test                    # watch logic tests on the JVM
./gradlew :wearPreview:renderWatchScreens      # docs/screenshots/watch/*-preview.png (round 450x450)
./gradlew -Pledgerline.localAndroidJar=<android.jar> :wearPreview:androidFrameworkCheck
./gradlew :wear:assembleDebug                  # with Android SDK + Google Maven (CI): wear-debug.apk
```

## Screens
Today ring (scroll or turn the bezel for the app list) · Recent (+ detail) · Quick add (bezel: ₹1 below
₹100, ₹5 to ₹500, ₹10 above; fast spin ×5; tick per detent; quick picks; account toggle; "Say it";
5 s Undo; works offline, queued until the phone confirms) · Goals → Can I buy it? (asks the phone) ·
Ask (system voice input → phone → Mac; answer shown and spoken with on-device TTS; Mac asleep / away /
busy / usage limit / not set up states) · Capture (pause 30 min / 1 h / until resumed, resume) ·
Insights · Settings (speak answers, haptics, sync queue).

## Verified only on CI or the real watch
- Everything under `data/ service/ tile/ complication/ ui/` compiles only where Google Maven resolves.
  The androidx/Play-services calls were checked by hand against androidx `api/current.txt` files.
- Bezel pixels per detent (`BezelDial.DEFAULT_PX_PER_DETENT = 48`) need tuning on the Galaxy Watch.
- Ambient (always-on) styling exists in the faces (`LocalAmbient`) but the activity doesn't enter ambient
  mode yet (needs `androidx.wear:wear` AmbientLifecycleObserver, not in the catalog).
