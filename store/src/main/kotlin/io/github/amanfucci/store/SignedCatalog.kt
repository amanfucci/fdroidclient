package io.github.amanfucci.store

import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.json.JSONObject

const val CATALOG_LIFETIME = 7L * 86400
private const val PUBLIC_KEY = "MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEApk3VpTwrdCh2WABEyW9iDTgsUEjPHWjSOmPHiqnJ+b2xnSFMxu0IEtYxDb/hC4Y2Tn3wbyHL2z1QTYTzZU5g/O1ggO6zyeEdnQTC9dvoiros7RRSCeHlHmCkcztJk9DfmjRVKePAvwxrdEHITEc1JCgg3++/MTFZIDWyBqW/p3cOVlJv+5NBl9VLjMMTAyFfXZR82eVDGPKksAtsU1xzD/ZE9gogOlqeO+CyFgdm+Ze2ddpGUhovcmZPQ2TMlWURCdyhOShPMZCDYqDkrmh18rO44npq/7UEz/oFknBR20709AtvQtDc7aLVS5QTRuftZWB752uDwaxWkwEFiTCgwvrn9v2GgnvEaks+QAv4z0w9Z+VweXnd381bwx49ZGQc1JasjkLAqR/QMbaLi+jZJ18vhPdMn2EgSskdaHdkdS6G6hWokYOhA6B8uxeaFnW7R/bvMNaXgSuEn+YHZsV4kFjJVMyD9V77fdENl32NZvkkRFtrMeeXlUlc53o+MCc1AgMBAAE="
internal const val DOMAIN = "Amanfucci Store catalog v1\n"
private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+")
private val repoPattern = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}")
private val hashPattern = Regex("[a-f0-9]{64}")
private val platforms = setOf("universal", "arm64-v8a", "armeabi-v7a", "x86", "x86_64")

data class Variant(val abi: String, val name: String, val size: Long, val hash: String, val code: Long, val minSdk: Int, val native: List<String>)
data class Listing(val generated: Long, val tag: String, val version: String, val variants: List<Variant>) {
    fun asset(app: App, abis: List<String>, sdk: Int): Asset? {
        for (abi in abis + "universal") {
            val file = variants.singleOrNull { it.abi == abi && it.minSdk <= sdk && (it.native.isEmpty() || it.native.any { cpu -> cpu in abis }) } ?: continue
            return Asset(app, tag, file.name, file.size, file.hash, file.code, file.minSdk)
        }
        return null
    }
}

data class Snapshot(val generated: Long, val apps: List<App>)

private fun JSONObject.text(key: String, max: Int, empty: Boolean = false): String {
    val value = get(key) as String
    require(value.codePointCount(0, value.length) <= max && (empty || value.isNotBlank()))
    require(value.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' })
    return value
}

internal fun verifyCatalog(
    envelope: String, now: Long, minimum: Long,
    key: PublicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(PUBLIC_KEY)))
): Snapshot {
    require(envelope.length <= 1_048_576)
    val signed = JSONObject(envelope)
    val bytes = Base64.getDecoder().decode(signed.getString("payload"))
    val verifier = Signature.getInstance("SHA256withRSA")
    verifier.initVerify(key)
    verifier.update(DOMAIN.toByteArray())
    verifier.update(bytes)
    require(verifier.verify(Base64.getDecoder().decode(signed.getString("signature"))))
    val root = JSONObject(String(bytes, Charsets.UTF_8))
    require(root.getInt("schema") == 1)
    val generated = root.getLong("generated")
    require(generated >= minimum && generated in (now - CATALOG_LIFETIME)..(now + 3600))
    val apps = root.getJSONArray("apps")
    require(apps.length() in 1..100)
    val repos = mutableSetOf(App.Store.repo.lowercase())
    val ids = mutableSetOf(App.Store.id.lowercase())
    val result = (0 until apps.length()).map { i ->
        val item = apps.getJSONObject(i)
        val repo = item.text("repo", 100)
        val id = item.text("id", 255)
        require(repoPattern.matches(repo) && repos.add(repo.lowercase()))
        require(packagePattern.matches(id) && ids.add(id.lowercase()))
        App.catalog.forEach { known ->
            if (known.repo.equals(repo, true) || known.id.equals(id, true))
                require(known.repo.equals(repo, true) && known.id == id)
        }
        val tag = item.text("tag", 137)
        require(tagPattern.matches(tag))
        val icon = item.text("icon", 8192, true)
        if (icon.isNotEmpty()) require(Base64.getDecoder().decode(icon).size in 8..6144)
        val assets = item.getJSONArray("assets")
        require(assets.length() in 1..platforms.size)
        val abis = mutableSetOf<String>()
        val names = mutableSetOf<String>()
        val variants = (0 until assets.length()).map { j ->
            val file = assets.getJSONObject(j)
            val abi = file.text("abi", 12)
            val name = file.text("name", 160)
            val hash = file.text("hash", 64)
            val size = file.getLong("size")
            val code = file.getLong("code")
            val minSdk = file.getInt("minSdk")
            require(abi in platforms && abis.add(abi) && names.add(name))
            require(filePattern.matches(name) && !name.contains("debug", true))
            require(hashPattern.matches(hash) && size in 1..MAX_APK && code > 0 && minSdk in 1..1000)
            val native = file.optJSONArray("platforms")?.let { values ->
                require(abi == "universal" && values.length() in 1..8)
                (0 until values.length()).map { values.getString(it) }
            }.orEmpty()
            Variant(abi, name, size, hash, code, minSdk, native)
        }
        App(item.text("title", 80), repo, id, item.text("description", 200, true).ifBlank { repo },
            Listing(generated, tag, item.text("version", 80), variants), icon)
    }
    return Snapshot(generated, result)
}

fun archiveMatches(asset: Asset, apk: Identity): Boolean =
    asset.app.id == apk.id && asset.code == apk.code && asset.minSdk == apk.minSdk

class CatalogChanged : Exception()

// The list can refresh while Android is asking the user for permission.
internal fun Snapshot.resolveSelection(previous: App) =
    apps.singleOrNull { it.id == previous.id && it.repo.equals(previous.repo, true) } ?: throw CatalogChanged()
