# Design decisions and release evidence

[Handbook](README.md) · [Operations](operations.md)

This record explains the requirements, alternatives, trade-offs and evidence behind the shipped design. It covers the store through version 1.2.0. Proposed checks in the operations guide describe what to test, not a claim that every device passed.

## 1.0.0 — One installer for a single publisher

**Requirement.** Distribute signed Android releases across multiple projects without maintaining a separate updater inside every app.

**Decision.** Build a separate Android application inside the F-Droid client fork. Keep the upstream application target available, reuse its bounded download verifier and use Android installer sessions. The store has its own ID, no repository editor and no handler for arbitrary APK links. The original nine entries bound exact repositories to Android IDs.

**Trade-off.** A small, fixed list made the initial trust boundary easy to inspect. Every new app required a client change. Limiting sources also means this application cannot act as a general F-Droid repository browser. The nine entries survive as bootstrap data and reserved identities.

**Evidence.** [Original store change](https://github.com/amanfucci/fdroidclient/pull/1), [build definition](../build.gradle.kts), [manifest](../src/main/AndroidManifest.xml) and [identity checks](../src/main/kotlin/io/github/amanfucci/store/Catalog.kt).

## 1.1.0 — Give the store a recovery channel

**Requirement.** Allow the installed store to acquire future store versions without another manual download each time.

**Decision.** Add a separate entry for the store and a manual update control. Keep the Android package and signing identity stable. Query the fork's own releases and check the store last during automatic passes. Keep the opt-in preference across replacement and restore missing scheduling state.

**Trade-off.** Version 1.0 still needs one manual upgrade. The separate release channel requires a specific stable tag and filename, but lets the store receive fixes even if the app catalog becomes unreadable. A private build artifact cannot serve anonymous installations. Publishing the signed binary and matching source is a distinct release step.

**Evidence.** [Self-update change](https://github.com/amanfucci/fdroidclient/pull/2), [1.1.0 release](https://github.com/amanfucci/fdroidclient/releases/tag/signed-v1.1.0-5141b0ff) and [replacement handling](../src/main/kotlin/io/github/amanfucci/store/Updates.kt).

## 1.2.0 — Discover new apps centrally

**Requirement.** A newly eligible repository should appear without a new client release. Ownership alone is insufficient because an account can contain desktop projects, forks, experiments or unsigned builds.

**Decision.** Move repository discovery and APK inspection to a scheduled publisher. Give each device a signed snapshot with labels, icons, versions and compatible file choices. The device verifies both the snapshot and the downloaded APK. Keep first installation explicit even when automatic updates are enabled.

**Trade-off.** The publisher performs downloads and inspection once per run. Devices can read a single catalog instead of enumerating repositories and fetching every candidate themselves. The cost is a publication delay, dependence on a working signer and a bounded stale-data window. A bad candidate can prevent a new generation from passing validation. Keep the last accepted snapshot available for a limited time.

**Evidence.** [Dynamic catalog change](https://github.com/amanfucci/fdroidclient/pull/3), [1.2.0 release](https://github.com/amanfucci/fdroidclient/releases/tag/signed-v1.2.0-8adc3773), [schema checks](../src/main/kotlin/io/github/amanfucci/store/SignedCatalog.kt) and [negative tests](../src/test/kotlin/io/github/amanfucci/store/SignedCatalogTest.kt).

## What the tests establish

| Evidence | What it establishes | What remains outside that evidence |
| --- | --- | --- |
| [Resolver tests](../src/test/kotlin/io/github/amanfucci/store/CatalogTest.kt) | Reject foreign URLs, ambiguous assets, wrong signers, debug builds and downgrades in fixtures | Android's final decision on a specific device |
| [Signed catalog tests](../src/test/kotlin/io/github/amanfucci/store/SignedCatalogTest.kt) | A new identity can appear without automatic first installation. Modified, stale or conflicting input is rejected. | Future changes to GitHub API responses |
| [Android smoke procedure](../ci/device-smoke.sh) | Launch, opt-in, forced job execution, opt-out and cancellation | Natural scheduling, silent replacement or all Android versions |
| [Published 1.2.0 files](https://github.com/amanfucci/fdroidclient/releases/tag/signed-v1.2.0-8adc3773) and [previous resolver](https://github.com/amanfucci/fdroidclient/blob/5141b0ff99db969d967b4ae1b0f3d24624ac4877/store/src/main/kotlin/io/github/amanfucci/store/Catalog.kt) | The release can be independently downloaded and checked against the prior client contract | Preservation of every user's settings during installation |

### Release observations

The 1.0-to-1.1 Android 15 replacement exercise passed with automatic updates on and off. In the 1.1-to-1.2 exercise, two emulator attempts failed to locate the old version's switch before replacement. The cause was unresolved. A separate signing run produced the released 1.2 APK. The previous resolver selected the public asset and the downloaded bytes matched the verified file. Treat **1.1-to-1.2 preference retention and unattended installation as unconfirmed** until tested on a device.

The distinction matters when diagnosing a report of “no updates.” During the 1.2 rollout the release was still a draft when a user checked. The public resolver excludes drafts by design. Check publication state before changing the client or asking the user to reinstall.

## Maintenance priorities

1. Keep a reproducible signed upgrade test that records which screen Android displayed on a failure. Check job state before relaunch and afterwards.
2. Keep catalog compatibility tests for older clients, newly discovered packages, multi-architecture APKs and interrupted refreshes.
3. Preserve the separation between building, signing and publication. A successful build alone should never be interpreted as a public release.
