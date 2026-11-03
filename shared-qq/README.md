# Shared QQ consumer components

Status: maintained source/build candidates. These components are not an independent .owo and are not automatically deployed by Setup. Desktop tests do not establish device acceptance.

## Maintained layout

- `shared-java/dev/owornate/shared/PublicHideState.java`: strict public-state parser used by PowerGuard and BluePoint.
- `powerguard/`: PowerGuard, policy, sleep latch, guard shell control, and pure Java tests.
- `bluepoint/native-src/`: editable BluePoint native helper source.
- `systemui/qq-hook.js`: candidate HeySystemUI QQ hook.
- `tests/qq-hook.test.js`: Frida-facing fixture with fake Settings, OEM history, active notifications, observer, battery, and command file.
- `scripts/`: parameterized JDK/Android SDK build and test entrypoints.
- `dist/`: only the two local JARs, their SHA-256 files, and test logs.

Desktop historical originals and private pre-change evidence remain outside the public source archive. This directory contains maintained sources, not a second evidence archive.

## Public protocol

`Settings.System` key: `owornate_hide_public.dev.owornate.hide`

```json
{"version":1,"publisher":"dev.owornate.hide","state":"hidden"}
```

Accepted states are exactly `hidden`, `shown`, and `unavailable`. Java and SystemUI consumers first apply the same strict wire-syntax rules, then use Android's `org.json` or JavaScript `JSON.parse` for values. This explicitly rejects duplicate keys (including escaped duplicate names and nested objects), comments, nonstandard numbers, and non-JSON whitespace; it does not rely on Android's lenient parser or silently accept JavaScript's last duplicate value. Version must be the numeric literal `1`, with the exact publisher and state and no trailing token. Missing data, the settings `null` token, malformed or wrong-typed JSON, wrong version/publisher, and unknown state tokens parse as `unknown`. Case variants do not count as valid states. Unknown extra fields remain accepted when their JSON is valid. This consistency fix was added on 2026-11-03.

Provider-hold behavior is identical in PowerGuard, SystemUI, and BluePoint:

- `hidden` establishes the hide hold.
- `shown` and `unavailable` release only the hide hold.
- `unknown` never releases an established hold and never triggers recovery.
- A fresh install with no publisher starts with no hide hold, so absence alone does not add a new permanent QQ force-stop.
- PowerGuard persists the last explicit provider state in its private file `/data/local/tmp/wearqq-powerguard/hide-public-state`. On process restart it restores that hold before both normal and `restoreOnly` branches, then a current `unknown` leaves it unchanged. SystemUI and BluePoint accept PowerGuard's `hideHold=true` status as a restart bootstrap when the public value is unknown; they never use the old `codex_watchhide_native` key. The candidate status format is `version=5`.
Releasing the hide hold does not clear `manualPaused`. Charging, `disturb_mode`, the MCU sleep latch, off-wrist delay, wrist-unknown, explicit-resume checks, and their existing priority remain unchanged. A transient protocol read failure is therefore not treated as a general PowerGuard failure; power reads still fail closed and sleep-mode recovery remains conservative.

Both `control` context-sync and the UI `unhide` command now route through `evaluate("unhide", true)`. The disabled-state resume fallback requires `policy.mayResume(now())`; it no longer calls `resumeQQ(true)` unconditionally. `PowerGuardCallerTest` is a static source/call-routing check: it matches source text for these real caller bodies, the conditional fallback, status version 5, and restore-before-`restoreOnly` ordering. It does not execute the extracted methods.

## QQ notification cleanup

On explicit hidden entry, including process startup while hidden is restored, the SystemUI hook performs two independently package-filtered passes:

- OEM history comes from `Manager.f()`; each record is accepted only when `record.f()` equals `com.tencent.qqlite`. Accepted records are sent through the single-record UI removal and list cancel paths. Global `r()` and `cancelAllNotifications()` are absent.
- Active Android notifications come from `getActiveNotifications()`. Only entries whose `getPackageName()` equals `com.tencent.qqlite` are passed to `cancelNotification(key)`.

The posting gate remains an exact-package filter on `StatusBarNotification.getPackageName()`. Repeated hidden evaluations do not repeat cleanup.

## Build and test

Both toolchain locations are explicit arguments; no historical machine path is embedded.

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\shared-qq\scripts\test.ps1 -JdkHome <jdk-root> -JsonJar <json-20240303.jar>
powershell -NoProfile -ExecutionPolicy Bypass -File .\shared-qq\scripts\build-powerguard.ps1 -JdkHome <jdk-root> -SdkRoot <android-sdk-root> -Platform android-35 -BuildTools 35.0.0
powershell -NoProfile -ExecutionPolicy Bypass -File .\shared-qq\scripts\build-bluepoint.ps1 -JdkHome <jdk-root> -SdkRoot <android-sdk-root> -Platform android-35 -BuildTools 35.0.0
```

The build scripts compile Java 8 bytecode, run D8 with `--min-api 27`, and produce deterministic DEX-only JARs using fixed ZIP timestamps. Tested with JDK 21.0.12.1+1; the latest candidates use SDK platform `android-37.0` and build-tools `36.0.0` (earlier candidates used platform/build-tools 35). They do not invoke ADB, build an APK, sign, install, or deploy.

`-EvidenceRoot <new-directory>` preserves each run instead of overwriting logs. The 2026-11-03 run passed 344 assertions: public parser 45, PowerGuard policy 131, sleep state 114, static source/call-routing checks 11, and QQ Hook fixture 43. The new wire cases cover platform syntax differences, duplicate state attempts and preservation of an existing hide hold without recovery. Private local evidence retains earlier candidates separately; use `-EvidenceRoot` to record a new run on your machine.

Current stable local outputs:

- `dist/powerguard/guard.jar`: 16,816 bytes, SHA-256 `E1D93EC2E8FE5DDF6891F3AB84F5D427865BCF41B6436C59E47DD35679DD8F6D`.
- `dist/bluepoint/blue-point.jar`: 14,986 bytes, SHA-256 `B0E1B202460819262B9AC7C9ACAEBEB9C4289FE330E027D08146FEEEDB639347`.

## SystemUI composition contract

Candidate source: `shared-qq/systemui/qq-hook.js`.

Expected base is the deployed QQ hook identified by SHA-256 `a7670883f53fd663c23b869194e398b1c38fd8efc92302acd2d8cb810fded5fb` (Desktop v3 source `WatchHide/work/watchhide-native/qq-hook.js`). Runtime integration fields are:

```text
QQ_BASE=/data/local/tmp/watchhide/qq/hook.base.js
QQ_BASE_SHA_FILE=/data/local/tmp/watchhide/qq/base.sha256
QQ_HOOK=/data/local/tmp/watchhide/qq/hook.js
QQ_BASE_SOURCE=/data/user/0/dev.codex.watchworkshop/files/shared-qq/qq-hook.js
```

The QQ-specific source may be copied into `QQ_BASE_SOURCE` only when PowerGuard and BluePoint candidates are ready for the same deployment round. Verify the staged candidate SHA, then run the existing base-only integration command:

```sh
sh /data/user/0/dev.codex.watchworkshop/files/widget-host/widget-manage.sh systemui-base-install <lower-case-sha256>
```

That command validates the initial known hook base and wraps every base write, composite publication and SystemUI reload in rollback. Its fixed path updates only `QQ_BASE`, `QQ_BASE_SHA_FILE`, the QQ composite registration and `QQ_HOOK`; it does not republish or restart Launcher or Settings. Do not overwrite `qq/hook.js` directly after a composite exists. This turn intentionally stops before source staging or device deployment.

Host rollback contract: the first upgrade into a `statePublisher: hide-v1` package must roll back to the pre-protocol package by publishing `unavailable`; removing the capability in a later version must also publish `unavailable`. That explicit release prevents a later old-hide rollback from leaving QQ held by a stale provider hold.

## Historical origin notes

- PowerGuard v4 sources and tests originated under the Desktop exchange bundle at `工程/work/wearqq-powerguard`; original `PowerGuard.java` SHA-256 `76F7D88D0309141F97AF8793F6A4C3EC3D0361C72E21D01B162BC9F1F4F004E6`.
- BluePoint v2 sources originated at `工程/work/qq-blue-indicator-20261006/native-src/dev/codex/wearqq/blue`; original `BluePoint.java` SHA-256 `3E1F41B9675A698263A35BDAACDCA5FE93E065EA2D97615C43A0B8E75E157DF9`.
- QQ SystemUI hook v3 originated at `工程/WatchHide/work/watchhide-native/qq-hook.js`, SHA-256 `A7670883F53FD663C23B869194E398B1C38FD8EFC92302ACD2D8CB810FDED5FB`.
- Exact pre-change duplicates for this round are in the workspace path named above. The original Desktop directories are preserved.
