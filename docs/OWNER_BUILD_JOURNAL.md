# Owner build of Immich Picker 1.x

## CURRENT STATE / NEXT STEP
Goal: v1.0.1 plus (1) one-tap access button through Shizuku, (2) failed searches reported as failures, (3) phone folders and Immich albums in one list.
State: hand-driven session 51734 on 8cceef6 (owner.1, API 36): sign-in, Cloud Settings, mixed photos, albums (Trips once with 3 photos, WhatsApp Images, Cloud Only, second Camera = cloud3) and picking a server-only photo SEEN WORKING. Access button never showed: Android says supported for any installed provider. Fixed in owner.2 (button until active, status re-check on resume). NEXT: build owner.2, put its run id in tools/live_run_id, new live session, press the button by hand and read device_config back.

## Plan (each step and the check that proves it)
1. Button: port of upstream v0.5.2 DeviceConfigUserService + Shizuku API 13.1.5. Check: real Shizuku 13.6.0 on the emulator, Maestro presses the button, then `device_config get` returns com.immichpicker.app in both namespaces.
2. Search: Android's picker stores an empty reply as a finished search. Check: instrumented test calls the real provider; HTTP 500 must throw, an empty 200 must return 0 rows.
3. Albums: port of the 0.5.0-albums build. Check: Maestro in the real picker finds Trips once with 3 photos, WhatsApp Images, Cloud Only, "Camera (cloud)".
The emulator can answer all three. It cannot show the phone's newer picker design or speed with the real library.
Tools: Maestro 2.14.0 (published UI driver) for every tap; Shizuku start command from its 13.6.0 release notes.

## Risks
- Signed with the owner's fixed key, so it cannot update over the developer's APK: uninstall that one first. Developer updates will not install over this build.
- Shizuku must be running while the button is pressed; the setting itself is written once. One phone restart afterwards (upstream 0.5.2 instructions).
