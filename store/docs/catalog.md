# Publishing apps and reading the catalog

[Handbook](README.md) · [Live signed file](https://raw.githubusercontent.com/amanfucci/fdroidclient/store-catalog/catalog.json) · [Example snapshot in Git](https://github.com/amanfucci/fdroidclient/blob/61cc474327835bc4705752d631771941390c6b94/catalog.json)

## Getting a new app listed

1. Publish from an active public repository under **amanfucci**. A public fork can qualify. Keep the GitHub description current. Use a unique Android application ID and a visible launcher activity for reliable detection on newer Android versions.
2. Build a non-debug, standalone APK using the established signing process. Increase the Android version code. Check the package, minimum SDK, native libraries and signer using the [release checks](operations.md). A split requiring a separate base or configuration APK cannot be installed by this client.
3. Publish a stable GitHub release. For example, a version named 2.4.0 at a commit beginning with `abcdef12` would use `signed-v2.4.0-abcdef12`. Attach `app-release-signed.apk` or unambiguous per-architecture assets such as `app-arm64-v8a-release-signed.apk`. Supply one eligible file per ABI. GitHub must report the size, SHA-256 digest and uploaded state. See [release metadata](https://docs.github.com/en/rest/releases/releases#list-releases).
4. Wait for the next successful discovery run and tap **Refresh**. Catalog generation runs separately from phone checks, so a phone refresh cannot force the publisher to run. The publisher targets 04:21 and 16:21 UTC. [Scheduled Actions can be delayed](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#schedule).
5. Verify the app appears with the intended ID, title, version and a compatible APK. A missing app should still require **Install**. Removing a listing stops offering that app through the catalog and leaves installed copies alone.

A new repository does not need a client edit to appear. Arranging an approved build and signature for a new project is a separate publishing task. The first nine repository-to-package bindings remain reserved. The store itself is excluded to avoid depending on the catalog for its own recovery.

## From repository to signed bytes

The publisher enumerates the owner's public repositories and examines release metadata. It skips drafts, prereleases and releases without matching assets. It inspects APKs from the first qualifying release of each repository. It validates file hashes and signatures, reads Android metadata and checks that variants agree on package, title and version name. It selects a small raster icon from the APK or supported repository paths at the release tag. The client can draw a letter tile if no icon is available.

The discovery stage has no signing credentials. A separate runner validates the data, signs the payload and publishes an envelope on the `store-catalog` branch. This branch is generated data. Fix the source release or publisher, then regenerate. Editing signed bytes directly invalidates the signature. The public contract is implemented in [SignedCatalog.kt](../src/main/kotlin/io/github/amanfucci/store/SignedCatalog.kt) and [CatalogRepository.kt](../src/main/kotlin/io/github/amanfucci/store/CatalogRepository.kt).

### Wire format

The outer JSON contains two standard Base64 strings, `payload` and `signature`. Decode the payload once. Verify `SHA256withRSA` using the pinned X.509-encoded RSA public key over the UTF-8 bytes of `Amanfucci Store catalog v1`, one LF byte, then the **exact decoded payload bytes**. Whitespace or key ordering changes those bytes. Parse the payload only after verification.

This fictional decoded payload illustrates the shape. Its timestamp and dummy digest make it unsuitable for distribution.

```json
{
  "schema": 1,
  "generated": 1800000000,
  "apps": [{
    "repo": "Example",
    "id": "org.example.notes",
    "title": "Notes",
    "description": "A notebook for Android",
    "icon": "",
    "tag": "signed-v2.4.0-abcdef12",
    "version": "2.4.0",
    "assets": [{
      "name": "app-release-signed.apk",
      "abi": "universal",
      "platforms": ["arm64-v8a", "x86_64"],
      "code": 24,
      "minSdk": 28,
      "size": 72154,
      "hash": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    }]
  }]
}
```

| Reader check | Consequence |
| --- | --- |
| Envelope up to 1,048,576 characters, schema 1, 1–100 apps | Unsupported formats and empty catalogs fail validation. |
| Unix seconds, at most seven days old and one hour ahead, at least the saved generation | Clock errors can block updates. Equal generations reuse a valid cached snapshot. |
| Unique case-insensitive repository and package names | Neither the reserved store identity nor an existing bootstrap pair can be reassigned. |
| Title and version up to 80 code points, description up to 200 | Blank descriptions fall back to the repository name. Certain control and direction characters are rejected. |
| Optional image content represented by an empty string or up to 8,192 Base64 characters | Rendering checks PNG format and dimensions up to 96 by 96 pixels before decoding the full bitmap. |
| 1–5 variants, unique names and ABI labels | Supported labels are arm64-v8a, armeabi-v7a, x86, x86_64 and universal. |
| Positive code, positive size up to 536,870,912 bytes, lowercase 64-digit SHA-256 | The archive still has to match the package, declared code, minimum SDK and signer. |

For the example above, a 64-bit ARM phone running API 28 can use the universal asset. An x86-only device cannot. The optional `platforms` field describes native libraries within a universal file. The reader prefers a device-specific ABI in [Android's order](https://developer.android.com/reference/android/os/Build#SUPPORTED_ABIS), then tries universal. An app's visible version name does not determine upgrade ordering.

### Trust boundaries

* The [URL builder and endpoint checks](../src/main/kotlin/io/github/amanfucci/store/Catalog.kt) construct the GitHub download URL from the fixed owner, validated repository, tag and filename. Catalog metadata cannot select a free-form download host.
* The catalog signature authenticates metadata. The asset hash identifies bytes. The APK certificate and package identify the installed application. A valid signature alone does not establish that the source code is safe.
* The release certificate and catalog public key relate to the same signing identity. Compromise affects both channels. A change of signer needs a planned client migration because this version compares a single current certificate. See [Android app signing](https://developer.android.com/studio/publish/app-signing).
* Freshness limits replay relative to the device clock and saved generation. They cannot detect every omitted release or a replay within the allowed window on a new device. Removal from a feed cannot revoke an APK already installed.

Test changes against [SignedCatalogTest.kt](../src/test/kotlin/io/github/amanfucci/store/SignedCatalogTest.kt) and [CatalogTest.kt](../src/test/kotlin/io/github/amanfucci/store/CatalogTest.kt). Exercise an old reader before publishing a schema change. Ship a compatible reader first if the new payload would invalidate the entire list.
