package io.github.amanfucci.store

import java.io.IOException
import java.net.URL
import org.json.JSONArray

const val SIGNER = "9da2a180622992e0d3197455166b1b07a2cb3f974410bfc375c2320eecf6182b"
const val MAX_APK = 536870912L

class App(
    val title: String, val repo: String, val id: String, val category: String,
    val listing: Listing? = null, val icon: String = ""
) {
    // Bootstrap identities for offline first launch and the independent self-update channel.
    companion object {
        val Caffeine = App("Caffeine Health", "CaffeineHealth", "com.uc.caffeine", "Caffeine tracker")
        val Kori = App("Kori", "Kori", "org.yangdai.kori", "Notes")
        val Macro = App("MacroBandit", "macrobandit", "at.macrobandit.app", "Nutrition")
        val Med = App("MedTimer", "medTimer", "com.futsch1.medtimer", "Medication reminders")
        val Mood = App("Mood Fieldnotes", "mood-cairns", "io.github.amanfucci.moodcairns", "Mood journal")
        val Shelf = App("ShelfTally", "baly_groceries_tracker", "io.github.amanfucci.shelftally", "Groceries")
        val Studia = App("Studia", "studia", "com.khawar.studia", "Study timer")
        val Tend = App("Tend", "tend", "com.jksalcedo.tend", "Relationships")
        val Vector = App("Vectorint", "Vectorint", "io.github.kamui2040.vectorint", "Expenses")
        val Store = App("Amanfucci Store", "fdroidclient", "io.github.amanfucci.store", "Store updates")
        val catalog = listOf(Caffeine, Kori, Macro, Med, Mood, Shelf, Studia, Tend, Vector)
        val entries = catalog + Store
    }

    override fun equals(other: Any?) = other is App && id == other.id
    override fun hashCode() = id.hashCode()

    val releases get() = "https://github.com/amanfucci/$repo/releases"
    val api get() = "https://api.github.com/repos/amanfucci/$repo/releases?per_page=20"
}

data class Asset(val app: App, val tag: String, val name: String, val size: Long, val hash: String, val code: Long? = null, val minSdk: Int? = null) {
    val url get() = "${app.releases}/download/$tag/$name"
    val label get() = app.listing?.version ?: tag.removePrefix("signed-v").dropLast(9)
}

private val storeTag = Regex("signed-v[0-9]+[.][0-9]+[.][0-9]+-[a-f0-9]{8}")
internal val tagPattern = Regex("signed-v[A-Za-z0-9][A-Za-z0-9._-]{0,119}-[a-f0-9]{8}")
internal val filePattern = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,148}-signed[.]apk")
private val abiPattern = Regex("(?:^|-)(arm64-v8a|armeabi-v7a|x86_64|x86|universal)(?:-|[.])")
private val digestPattern = Regex("sha256:[a-f0-9]{64}")

private fun rank(app: App, name: String, abis: List<String>): Int? {
    if (app == App.Store) return if (name == "Amanfucci-Store-signed.apk") 0 else null
    if (!filePattern.matches(name) || name.contains("debug", true)) return null
    if (app == App.Med || app == App.Caffeine) {
        if (!name.endsWith("foss-release-signed.apk")) return null
    }
    val abi = abiPattern.find(name)?.groupValues?.get(1)
    if (abi == "universal") return if (app == App.Kori) abis.size else null
    if (abi == null) return if (app == App.Macro || app == App.Kori) null else 0
    return abis.indexOf(abi).takeIf { it >= 0 }
}

// The first compatible published stable release in the owner's release feed wins.
// The Android version code is checked on the actual APK, never inferred from its tag.
fun resolve(app: App, releases: JSONArray, abis: List<String>): Asset {
    for (i in 0 until releases.length()) {
        val release = releases.getJSONObject(i)
        if (release.opt("draft") != false || release.opt("prerelease") != false) continue
        val tag = release.getString("tag_name")
        if (!tagPattern.matches(tag) || release.isNull("published_at")) continue
        if (app == App.Store && !storeTag.matches(tag)) continue
        val files = release.getJSONArray("assets")
        val eligible = mutableListOf<Pair<Int, Asset>>()
        for (j in 0 until files.length()) {
            val file = files.getJSONObject(j)
            val name = file.getString("name")
            val priority = rank(app, name, abis) ?: continue
            val digest = file.optString("digest")
            val size = file.getLong("size")
            if (!digestPattern.matches(digest) || size !in 1..MAX_APK || file.optString("state") != "uploaded") continue
            val asset = Asset(app, tag, name, size, digest.removePrefix("sha256:"))
            if (file.getString("browser_download_url") == asset.url) eligible.add(priority to asset)
        }
        val best = eligible.minOfOrNull { it.first } ?: continue
        return eligible.filter { it.first == best }.singleOrNull()?.second
            ?: throw IOException("Ambiguous release")
    }
    throw IOException("No compatible signed release")
}

fun safeEndpoint(url: URL): Boolean =
    url.protocol == "https" && url.port in setOf(-1, 443) && url.userInfo == null &&
        url.host in setOf("raw.githubusercontent.com", "api.github.com", "github.com", "release-assets.githubusercontent.com",
            "objects.githubusercontent.com", "github-releases.githubusercontent.com")

data class Identity(val id: String, val code: Long, val signer: String, val minSdk: Int, val debug: Boolean)

fun compatible(app: App, apk: Identity, sdk: Int): Boolean =
    apk.id == app.id && apk.signer == SIGNER && !apk.debug && apk.minSdk <= sdk && apk.code > 0

fun allowed(app: App, apk: Identity, installed: Identity?, sdk: Int, automatic: Boolean): Boolean {
    if (!compatible(app, apk, sdk)) return false
    return if (installed == null) !automatic && app != App.Store
    else installed.id == app.id && !installed.debug && installed.signer == SIGNER && apk.code > installed.code
}
