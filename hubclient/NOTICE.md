# Third-party code in :hubclient

`src/main/kotlin/app/ledgerline/hub/protocol/` and the tests in `src/test/kotlin/app/ledgerline/hub/protocol/`
(except the files written for Ledgerline, listed below) are vendored from **Wristline**
(`kartik-py12/wristline`, folder `wear/protocol`, branch `hub/private-sessions`, commit `bb7f4c4`),
MIT licensed, Copyright (c) 2026 Kartik Sharma. The licence text is in `LICENSE-wristline`.
`testvectors/vectors.json` and `testvectors/gen-vectors.mjs` are the protocol's shared test vectors
(computed with Node/OpenSSL), copied unchanged.

Changes made while vendoring:

- Package `dev.kartik.claudewatch.protocol` renamed to `app.ledgerline.hub.protocol`; a header line
  naming the source was added to every file.
- `WatchClient`: one added constructor parameter, `relayAllowed: () -> Boolean` (default `true`, so the
  original behaviour is unchanged). Ledgerline passes the owner's "use my relay" switch, so the phone
  never dials a relay for Ledgerline unless the owner turned it on (hub-architecture.md section 5).
- Not vendored: `WatchCore.kt` and `SessionStore.kt` (Wristline's watch UI state), with their tests.

Written for Ledgerline (not vendored): everything under `app.ledgerline.hub` outside `protocol/`,
`FakeHub.kt` (test hub with app negotiation, QR pairing and a scripted Ledgerline worker) and every test
whose file does not carry the "Vendored from Wristline" header.

To update: copy the files again from a newer Wristline commit, re-apply the package rename and the
`relayAllowed` parameter, and run `./gradlew :hubclient:test` (the vector tests must still pass).
