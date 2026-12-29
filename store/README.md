# Amanfucci Store

A single-publisher Android store for Android 8.0 and newer. It is an independent distribution built in this F-Droid client fork. The store uses a separate package, `io.github.amanfucci.store`, and can coexist with upstream F-Droid. It has no repository editor, third-party index, arbitrary download link or shared-file installer.

## Getting started

1. Install the **Amanfucci Store** APK. Choose an app and tap **Install**. Android will ask you to allow installations from this source. Return to the store to continue.
2. Turn on **Automatic updates** and allow notifications. The store checks installed apps on an unmetered connection about twice a day. Android schedules the exact time. **Refresh** checks release labels. **Update** checks one installed app immediately, including over mobile data.
3. On Android 12 and newer, eligible updates can install unattended when the store is the installer of record or update owner and the target SDK meets Android's requirements. Otherwise Android can ask for confirmation. On older versions, open the notification to update in the store. A cancelled install can be retried manually. Turning automatic updates off cancels future checks.

An app installed by another source can require an initial confirmed update. A different signing certificate is never replaced. The store never uninstalls an app or automatically installs a missing one.

## Catalog

[Caffeine Health](https://github.com/amanfucci/CaffeineHealth/releases) · [Kori](https://github.com/amanfucci/Kori/releases) · [MacroBandit](https://github.com/amanfucci/macrobandit/releases) · [MedTimer](https://github.com/amanfucci/medTimer/releases) · [Mood Fieldnotes](https://github.com/amanfucci/mood-cairns/releases) · [ShelfTally](https://github.com/amanfucci/baly_groceries_tracker/releases) · [Studia](https://github.com/amanfucci/studia/releases) · [Tend](https://github.com/amanfucci/tend/releases) · [Vectorint](https://github.com/amanfucci/Vectorint/releases).

The [catalog](src/main/kotlin/io/github/amanfucci/store/Catalog.kt) binds repositories to Android IDs and the expected signer. Future apps require a reviewed catalog and manifest update. Existing apps require no in-app updater. Publish stable, non-draft GitHub releases tagged `signed-v<version>-<8 lowercase hex digits>` in increasing Android version-code order. Upload the corresponding `*-signed.apk` assets. The store reads the first eligible stable release among the most recent 20 and follows device ABI order. It checks the asset's GitHub URL, size and digest, then the Android archive's package, minimum SDK, debug flag, version code and signing certificate. Equal and older versions are skipped. Existing releases without a separate update manifest are supported.

Expected Android signer SHA-256:

```
9da2a180622992e0d3197455166b1b07a2cb3f974410bfc375c2320eecf6182b
```

## Privacy and permissions

The app contacts GitHub and its release asset hosts over HTTPS. Refreshing the list requests the nine public feeds. Background checks request feeds for installed eligible apps, so GitHub can infer which releases you check. No account, analytics, device-wide package query, external storage or root is required. Download and progress information stays in app-private storage. Installer sessions and local state let the store handle Android confirmation callbacks. A newly encountered APK may need one download to learn its actual version code. The store caches verified codes by digest.

## Build and verification

From this repository root, with JDK 21 and Android SDK 36:

```sh
bash ./gradlew --no-daemon -p store testDebugUnitTest assembleRelease
```

The unsigned output is `store/build/outputs/apk/release/store-release-unsigned.apk`. Keep release signing credentials outside this repository. Ordinary root builds still target the upstream client. For a checkout without unrelated screenshot assets use `GIT_LFS_SKIP_SMUDGE=1`.

Before distribution, test an initial install, a newer same-signer release, cancellation, a different signer and disabled automatic updates on Android. Confirm retained app data and that the OS reports this store as installer where required. A passing JVM suite cannot demonstrate unattended installation on a particular device.

The module is distributed under the [repository license](../LICENSE). It reuses the F-Droid [bounded download verifier](../libs/download/src/androidMain/kotlin/org/fdroid/download/glide/AutoVerifyingInputStream.kt) and [hash utilities](../libs/download/src/androidMain/kotlin/org/fdroid/fdroid/HashUtils.kt) and adapts the [PackageInstaller approach](../app/src/main/kotlin/org/fdroid/install/SessionInstallManager.kt). See [Android installation requirements](https://developer.android.com/reference/android/content/pm/PackageInstaller.SessionParams#setRequireUserAction(int)) and [GitHub release assets](https://docs.github.com/en/rest/releases/assets).

On a fresh, disposable Android 15 emulator, build `assembleDebug` as well and run `RUNNER_TEMP=$(mktemp -d) bash store/ci/device-smoke.sh`. This grants the test app installation access and checks the catalog, opt-in, job execution with no installed catalog apps and cancellation.
