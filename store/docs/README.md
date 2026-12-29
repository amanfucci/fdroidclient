# Amanfucci Store engineering handbook

This handbook describes [the 1.2.0 implementation](https://github.com/amanfucci/fdroidclient/tree/8adc377354223f59c056c980d5719fadb84c84f1/store). Start with [installation and permissions](../README.md) for a phone setup.

| Task | Start here |
| --- | --- |
| Understand what happens when someone taps Install | [Client execution](#client-execution) |
| Add a new app without rebuilding the store | [Publisher contract](catalog.md) |
| Diagnose an empty list, stalled download or missing update | [Operations](operations.md) |
| Understand the scope, trade-offs and limits of testing | [Decision record](decisions.md) |

## System map

There are two independent sources of updates. **Refresh** fetches a signed list of other apps. **Check for store updates** queries this fork's GitHub releases directly. A catalog outage can leave the store able to repair itself through a new release. See [Updates.kt](../src/main/kotlin/io/github/amanfucci/store/Updates.kt) and [Releases.kt](../src/main/kotlin/io/github/amanfucci/store/Releases.kt).

```mermaid
flowchart TD
    A[Owner publishes stable app APKs] --> B[Scheduled discovery and APK inspection]
    B --> C[Validate metadata and sign snapshot]
    C --> D[store-catalog branch]
    D --> E[Verify signature and freshness]
    E --> F[Local catalog and compatible variants]
    G[Store releases on this fork] --> H[Select stable store APK]
    F --> I{User request or installed app eligible for update?}
    H --> I
    I -->|Yes| J[Verify bytes and Android identity]
    I -->|No| K[Leave device unchanged]
    J --> L[Android PackageInstaller]
    L --> M[Success, failure or confirmation]
```

## Source map

Paths are relative to the store module. The Gradle wrapper lives one directory above it.

| File | Primary responsibilities | Review when changing |
| --- | --- | --- |
| [build.gradle.kts](../build.gradle.kts) | Application ID, version, API levels and source import of the fork's verifier | Toolchains, version bumps, upstream library changes |
| [AndroidManifest.xml](../src/main/AndroidManifest.xml) | Permissions, package visibility, activity, job service and receivers | New capabilities or Android compatibility |
| [StoreActivity.kt](../src/main/kotlin/io/github/amanfucci/store/StoreActivity.kt) | Builds UI in Kotlin, binds rows, manages pending permission requests, renders status | Button semantics, lifecycle, progress and cancellation |
| [Catalog.kt](../src/main/kotlin/io/github/amanfucci/store/Catalog.kt) | Bootstrap IDs, pinned certificate digest, direct release resolver, identity policy | URL and filename rules, downgrade prevention |
| [SignedCatalog.kt](../src/main/kotlin/io/github/amanfucci/store/SignedCatalog.kt) | Signature and schema verification, device variant selection, selection reconciliation | Format changes, trusted key, CPU compatibility |
| [CatalogRepository.kt](../src/main/kotlin/io/github/amanfucci/store/CatalogRepository.kt) | In-memory snapshot, atomic disk cache, timestamp floor | Offline use, concurrency and replay protection |
| [Releases.kt](../src/main/kotlin/io/github/amanfucci/store/Releases.kt) | HTTPS requests, redirects, timeouts, streaming digest and size checks | GitHub API and download behavior |
| [Updates.kt](../src/main/kotlin/io/github/amanfucci/store/Updates.kt) | Update policy, scheduling, retries, replacement recovery | Automatic eligibility and session state |
| [Installer.kt](../src/main/kotlin/io/github/amanfucci/store/Installer.kt) | Package inspection, install sessions, callbacks and notifications | Signer checks and Android confirmation handling |

## Client execution

### Launch and refresh

1. `StoreActivity.onCreate` restores a missing job if the saved preference is on. The UI can render the in-memory snapshot or the nine bundled entries immediately.
2. `reload` uses the single-threaded `storeExecutor` to open the saved catalog, verify it, and fetch a new one when due. Opening the activity normally reuses a successful check for one hour. The Refresh button forces a fetch.
3. `CatalogRepository.refresh` verifies the entire response before replacing `catalog-v1.json` through [AtomicFile](https://developer.android.com/reference/android/util/AtomicFile). A failed refresh leaves the previous file intact. The UI updates on the main thread.
4. `showCatalog` rebuilds rows with labels, descriptions, icons and Install or Update controls. The count includes listed entries that may be incompatible. A skipped row can mean a device mismatch or a different installed signer.
5. The bundled list is available before the first trusted snapshot. After a successful snapshot, a missing or expired cache requires a fresh verified list to install catalog apps. The direct store update channel remains available.

### One installation, from tap to callback

Suppose a user selects an app while the catalog refreshes. Android may first open the unknown-source permission screen. When the user returns, the current activity resumes the pending selection if permission was granted. The pending request is held in memory. If Android recreates the activity the user may need to tap again.

* **Resolve.** `Snapshot.resolveSelection` looks up the original Android ID and repository in the current snapshot. A renamed or removed binding requires a refresh. This permits updated metadata while protecting against a row changing identity.
* **Decide.** `Context.update` reads the installed identity. Automatic mode exits for missing packages or a disabled preference. A debug build or an unexpected signer is skipped. A known version code at or below the installed code avoids a download.
* **Transfer.** A temporary file in the app cache requires more than twice the declared APK size in free space. The [F-Droid stream](../../libs/download/src/androidMain/kotlin/org/fdroid/download/glide/AutoVerifyingInputStream.kt) enforces an upper bound and verifies SHA-256 at EOF. The store also checks the final byte count. The temporary file is deleted in a finally block.
* **Inspect.** Android reads the archive's package, current signing certificate, minimum SDK, debug flag and version code. A catalog APK must also match its signed code and minimum SDK. The store records a verified code by package and digest.
* **Commit.** `Context.commit` checks the installed package again, writes a full APK to an Android session, flushes it, saves session state synchronously and submits a callback. In automatic mode it rechecks the switch and installed identity. Cancelling a download is distinct from cancelling an already submitted Android operation.
* **Finish.** `InstallResult` checks both the session ID and intent action against saved state. A pending confirmation opens on the visible activity or via notification. A terminal result clears pending state. Android performs the final installation checks. See [PackageInstaller](https://developer.android.com/reference/android/content/pm/PackageInstaller).

### Automatic updates and recovery

The opt-in switch schedules persisted job **8001** with an unmetered network constraint and a 12-hour period. Android decides the actual execution time. The job refreshes the catalog, visits compatible installed apps serially and checks the store last because replacing the running package can end the process. Stopping the job cancels its worker future. Individual check failures request a retry. The last-check timestamp indicates a completed pass, not universal success. See [JobInfo.Builder](https://developer.android.com/reference/android/app/job/JobInfo.Builder#setPeriodic(long)).

On Android 12 and later an eligible automatic installation can request no user action. Android may still require confirmation depending on installer identity, update ownership, target SDK and other conditions. The store handles that callback. Older Android versions and missing installation access use a foreground update path. See [Android's conditions](https://developer.android.com/reference/android/content/pm/PackageInstaller.SessionParams#setRequireUserAction(int)).

### Persistent state

The following are implementation details in the private `store` SharedPreferences file. In the table, `id` denotes a package ID and `hash` denotes the asset digest. Use the UI to change preferences.

| State | Meaning and recovery |
| --- | --- |
| `auto`, `lastAuto`, `indexChecked` | Opt-in, background pass and successful foreground refresh timestamps. The latter two use milliseconds. |
| `catalogGeneration` | Highest accepted signed generation in Unix seconds. Clearing app data removes this protection and all preferences. |
| `release.id`, `hash.id`, `version.id.hash` | Last observed label, digest and verified Android code. A new digest can invalidate old status. |
| `session.id`, `started.id`, `pending.id`, `installTitle.id` | Correlate Android replies across process restarts and catalog changes. An automatic check leaves a session younger than 24 hours alone. A later timeout prompts a manual retry. |
| `status.id`, `manual.id`, `notified.id` | User-facing status, digest held after unsuccessful installation and digest already notified. A new digest can become eligible again. |

After Android sends [MY_PACKAGE_REPLACED](https://developer.android.com/reference/android/content/Intent#ACTION_MY_PACKAGE_REPLACED), `StoreReplaced` clears the store's stale session and attempts to restore the job if enabled. Launch also calls the restoration path. Testing only after relaunch cannot distinguish those two recovery mechanisms.
