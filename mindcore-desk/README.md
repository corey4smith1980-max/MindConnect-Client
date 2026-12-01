# MindCore-Desk Android agent (branded Plain App overlay)

This folder is an overlay on top of the pinned upstream
`nexus5novain-prog/MEscrowDesk-Suite` `MindConnect-Desk/plain-app` and `plain-web`
(commit pinned in `.github/workflows/build-mindcore-android-apk.yml`).

- `plain-app/**`, `plain-web/**`: MindCore-Desk branded files copied over upstream.
- `*.b64`: binary files (icons), base64-decoded by CI.
- `plain-app.deleted.txt`: upstream files the rebrand removes.

Baked defaults: ID 104.207.90.103:21116, relay 104.207.90.103:21117,
API http://104.207.90.103:21121, CDAP wss://mindcore.network/cdap,
key ddU+/IrwdxX+Y/CGwJK7Ap3/lGNvYrLMTXcizekHlWo=, server locked, LAN option on.
The wss CDAP URL is never host-swapped to the IP (it would fail TLS validation).

Build: push to branch `mindcore-android` or run the workflow manually.
Artifact: `mindcore-desk-android-agent-apk` -> `MindCore-Desk-4.0.0-arm64-v8a-debug.apk`.
