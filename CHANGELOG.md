# Owner build changelog

- 2026-12-25 06:10 v1.0.1-owner.2 (versionCode 1000102): the "Allow with Shizuku" button was never shown, because Android calls every installed provider "supported" whether it is allowed or not. It now shows until Immich Picker is the active provider, and the status is checked again when you return to the app.
- 2026-12-25 05:21 v1.0.1-owner.1 (versionCode 1000101), based on upstream v1.0.1: "Allow with Shizuku" button in Settings replaces the ADB commands; a search that failed is reported to Android's picker as a failure instead of "no results"; phone folders and Immich albums are one album list, same names combined, shared photos shown once. Signed with the owner's fixed key (SHA-256 1d2b21d1...).
