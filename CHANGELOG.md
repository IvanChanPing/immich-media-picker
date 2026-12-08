# Changelog

- 2026-12-04 17:21 Make provider indexing/sync job-owned and cancellable; retry unavailable media volumes without publishing partial snapshots. Seven JVM tests and syntax/XML checks passed; Android build and device validation pending.
- 2026-12-08 04:20 v0.4.4-searchfix (versionCode 11): failed searches now reach the photo picker as errors instead of empty results, so a search that failed once is asked again instead of showing "No results found" forever (commit 8b7a33a). Personal build adds SearchDiag (search outcome, no query text, posted to the box log collector). Signed with the fixed key /root/.config/keystores/immich-media-picker.keystore (SHA-256 1D:2B:21:D1:...).
