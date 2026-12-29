package io.github.amanfucci.store

import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SignedCatalogTest {
    private val now = 1800000000L
    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun variant(abi: String) = JSONObject()
        .put("name", "example-$abi-release-signed.apk").put("hash", "a".repeat(64))
        .put("size", 72154).put("code", 7).put("abi", abi).put("minSdk", 28)

    private fun app() = JSONObject().put("repo", "Example").put("id", "org.example.notes")
        .put("title", "Notes").put("description", "A new app").put("icon", "")
        .put("tag", "signed-v1.2.3-0123abcd").put("version", "1.2.3")
        .put("assets", JSONArray().put(variant("universal")).put(variant("arm64-v8a")))

    private fun signed(vararg apps: JSONObject, generated: Long = now): String {
        val bytes = JSONObject().put("schema", 1).put("generated", generated)
            .put("apps", JSONArray(apps.toList())).toString().toByteArray()
        val signature = Signature.getInstance("SHA256withRSA")
        signature.initSign(keys.private)
        signature.update(DOMAIN.toByteArray())
        signature.update(bytes)
        return JSONObject().put("payload", Base64.getEncoder().encodeToString(bytes))
            .put("signature", Base64.getEncoder().encodeToString(signature.sign())).toString()
    }

    private fun parse(data: String) = verifyCatalog(data, now, now - 60, keys.public)

    @Test fun discoversNewRepoWithoutInstallingAndRefreshesSelection() {
        val old = parse(signed(app())).apps.single()
        val current = parse(signed(app().put("title", "New title"))).resolveSelection(old)
        assertEquals("New title", current.title)
        assertFalse(current in App.catalog)
        val listing = requireNotNull(current.listing)
        val asset = requireNotNull(listing.asset(current, listOf("arm64-v8a"), 35))
        assertEquals("https://github.com/amanfucci/Example/releases/download/signed-v1.2.3-0123abcd/example-arm64-v8a-release-signed.apk", asset.url)
        assertTrue(listing.asset(current, listOf("x86"), 35)!!.name.contains("universal"))
        assertNull(listing.asset(current, listOf("x86"), 26))
        val apk = Identity(current.id, 7, SIGNER, 28, false)
        assertTrue(archiveMatches(asset, apk))
        assertFalse(archiveMatches(asset, apk.copy(code = 8)))
        assertFalse(allowed(current, apk, null, 35, true))
        assertTrue(allowed(current, apk, null, 35, false))
        assertTrue(allowed(current, apk, apk.copy(code = 6), 35, true))
        assertTrue(runCatching { parse(signed(app().put("repo", "Renamed"))).resolveSelection(old) }.isFailure)
    }

    @Test fun rejectsForgeryExpiryRollbackAndFutureDates() {
        val data = signed(app())
        assertTrue(runCatching { verifyCatalog(data, now, 0) }.isFailure)
        assertTrue(runCatching { parse(JSONObject(data).put("payload", "e30=").toString()) }.isFailure)
        assertTrue(runCatching { verifyCatalog(data, now + CATALOG_LIFETIME + 1, 0, keys.public) }.isFailure)
        assertTrue(runCatching { parse(signed(app(), generated = now - 61)) }.isFailure)
        assertTrue(runCatching { parse(signed(app(), generated = now + 3601)) }.isFailure)
    }

    @Test fun rejectsAmbiguityAndReservedNames() {
        val duplicate = app().apply { getJSONArray("assets").put(variant("universal")) }
        val invalid = listOf(app().put("repo", "../other"), app().put("repo", "FDroidClient"),
            app().put("id", App.Store.id), app().put("id", App.Kori.id), app().put("repo", App.Kori.repo),
            duplicate, app().put("tag", "latest"), app().put("title", "hidden\u202e"),
            app().put("assets", JSONArray().put(variant("universal").put("name", "../app-signed.apk"))))
        for (row in invalid) assertTrue(runCatching { parse(signed(row)) }.isFailure)
        assertTrue(runCatching { parse(signed(app(), app())) }.isFailure)
    }
}
