# Store release and recovery guide

[Handbook](README.md) · [Catalog publishing](catalog.md) · [Public releases](https://github.com/amanfucci/fdroidclient/releases)

## Pick the right operation

| Change | Required action |
| --- | --- |
| New app or a newer app APK | Publish an eligible app release, then verify the next catalog snapshot. |
| Store code, Android permissions or a new reader format | Build, sign, test and publish a new store APK. |
| Stale or malformed catalog | Inspect discovery and validation, fix the offending input, and regenerate. |
| Documentation only | Review links and examples. No APK version bump is needed. |

## Building and testing

Use a clean checkout of the reviewed commit, JDK 21, the Android SDK with platform 36, and the repository wrapper. The standalone Gradle project is selected by `-p store`. Run from the repository root.

```sh
git rev-parse HEAD
bash ./gradlew --no-daemon -p store testDebugUnitTest assembleDebug assembleRelease
```

The [build definition](../build.gradle.kts) imports two verifier sources from the fork. A checkout of the store directory alone is insufficient. If unrelated Git LFS screenshots block checkout, use `GIT_LFS_SKIP_SMUDGE=1` when cloning. The release output is `store/build/outputs/apk/release/store-release-unsigned.apk`. Never distribute the debug or unsigned file as an update.

On a **disposable Android 15 emulator** with a single connected device, run the [smoke script](../ci/device-smoke.sh). It installs a debug APK, grants test permissions, taps the switch, forces a job and tests cancellation. It uses the same package name as the release app and a different certificate. Use a clean emulator to avoid disturbing real user data.

```sh
adb devices
RUNNER_TEMP=$(mktemp -d) bash store/ci/device-smoke.sh
```

A debug store can report a different signing key for its own update check. Use a signed build for release-channel tests. A forced job bypasses scheduler constraints. It does not demonstrate a natural 12-hour wakeup.

## Release checklist

1. Increase `versionCode` and `versionName`. Check the [release history](https://github.com/amanfucci/fdroidclient/releases) and preserve `io.github.amanfucci.store`. Review the merged source revision and confirm the tested tree matches it.
2. Build without signing credentials. Transfer only the expected unsigned APK to the controlled signing job. Check its checksum, package and non-debug status. Sign with the established Android key. Keep the keystore and credentials out of the source tree and release assets.
3. Check both the previous and proposed signed files. Compare the signer against the [pinned fingerprint](../README.md#built-in-apps), confirm the new code is higher, and confirm the minimum SDK is appropriate. Use [apksigner](https://developer.android.com/tools/apksigner) and [AAPT2](https://developer.android.com/tools/aapt2) from Android Build Tools.

```sh
apk=Amanfucci-Store-signed.apk
apksigner verify --verbose --print-certs "$apk"
aapt2 dump badging "$apk" | head -n 12
sha256sum "$apk" > SHA256SUMS
sha256sum -c SHA256SUMS
```

4. Exercise both upgrade paths below. Keep evidence of any exceptions. The file hash changes per build. The certificate fingerprint identifies the key and should stay stable.
5. Create a tag at the reviewed source commit in the form `signed-vMAJOR.MINOR.PATCH-xxxxxxxx`. The suffix is the first eight lowercase hex characters of the commit. Create a stable draft targeting that commit. Include a corresponding source link and migration notes.
6. Attach exactly `Amanfucci-Store-signed.apk` and `SHA256SUMS`. Generate the checksum listing **after** naming the APK. Compare remote asset names, sizes and digests against the verified files. Publish only after authorization.
7. Test the public, unauthenticated feed and download. A successful signing job or draft upload leaves ordinary devices on the previous release. The reader examines the first 20 releases and requires a published stable matching tag and an unambiguous store asset. See [resolver](../src/main/kotlin/io/github/amanfucci/store/Catalog.kt).

### Independent download check

Run in a new directory. This example checks the immutable 1.2.0 release. For a future release substitute its tag and independently verified digest.

```sh
set -eu
tag=signed-v1.2.0-8adc3773
base="https://github.com/amanfucci/fdroidclient/releases/download/$tag"
curl -fsSLO "$base/Amanfucci-Store-signed.apk"
curl -fsSLO "$base/SHA256SUMS"
sha256sum -c SHA256SUMS
echo 'bac4dcf47b85f7f2c2a81400c3e88c922c8cbbc66697d38748c50c8f7a82833a  Amanfucci-Store-signed.apk' | sha256sum -c -
apksigner verify --print-certs Amanfucci-Store-signed.apk
```

The two files share a distribution channel. Check the printed certificate independently against the pinned value. To verify discovery, test the previous store's **Check for store updates** against the public feed and compare the selected bytes. Opening a direct link alone skips the resolver.

## Upgrade test matrix

| Case | Procedure | Expected observation |
| --- | --- | --- |
| Preference on | Enable in the previous signed version, record job state, then run `adb install -r Amanfucci-Store-signed.apk` | Job 8001 present before relaunch and afterwards. Switch remains on. |
| Preference off | Repeat on a separate clean device with the switch off | Job absent and switch remains off. |
| Real self-update | Use the previous signed store's manual control with a higher public version | Android accepts the same package and key. Reopened store displays the new version. |
| Unattended update | Leave an eligible device on an unmetered connection through a scheduled check | Record whether Android installed it, requested confirmation or deferred the job. |
| Refusal and retry | Cancel a confirmation, then check again | An automatic repeat of the declined digest is held. A manual retry remains available. |
| New app | Add a verified fixture with a new package and force a catalog refresh | A row appears. The package stays absent until selected. |

An in-place ADB upgrade checks Android replacement and preference retention. It cannot establish that the store initiated the update. For a failed UI assertion, capture the foreground package, XML and screen before retrying. Redact personal data from screenshots and logs.

## Troubleshooting

| Symptom | Check first | Recovery |
| --- | --- | --- |
| Store reports up to date | Installed version code, public release state, tag, asset name and digest | Use the store-specific button. Verify the release is visible while signed out. A draft cannot be installed through this feed. |
| New app missing | Publisher's latest successful generation, repository ownership, release type and certificate | Correct the release, regenerate, then refresh. Check for duplicate IDs and ambiguous APKs. |
| Saved list or refresh required | Device time, connectivity, catalog age and last successful publish | Fix the clock or publisher. Leave app data intact. Try the independent store update control if a reader fix is needed. |
| Different signing key | Debug installation or another distributor's build | Compare certificates. Back up or export data before considering a migration. Avoid uninstalling as a first step. |
| Incompatible device | API level and supported processor types | Publish a matching standalone variant. A universal filename alone does not guarantee support. |
| Download failed or GitHub limit | Network, rate limits, file size, digest and free space | Retry later. Correct inconsistent assets at the source. Never disable verification. |
| Waiting for Android | Installation permission, foreground prompt, notification permission and pending session | Open the notification or retry manually. A session can remain pending until Android replies or a later timeout check runs. |
| No background checks | Switch, job registration and unmetered network availability | Inspect job state, reopen the store and check Android restrictions. A scheduled job is not proof of installation. |

These commands inspect an authorized test device without changing its settings.

```sh
adb shell cmd jobscheduler get-job-state io.github.amanfucci.store 8001
adb shell appops get io.github.amanfucci.store REQUEST_INSTALL_PACKAGES
adb shell getprop ro.product.cpu.abilist
adb shell getprop ro.build.version.sdk
adb shell dumpsys package io.github.amanfucci.store | grep -E 'versionCode|versionName'
```

For a bad rollout, suspend further distribution, preserve the failed asset's digest and identify affected version codes. Publish corrected code with a higher version code and the same trusted signer. For a catalog error, regenerate a corrected snapshot with a newer timestamp. Simply restoring old bytes can fail freshness checks. For suspected signing-key compromise, stop signing and investigate before distributing more builds.
