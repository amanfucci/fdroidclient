package io.github.amanfucci.store

import java.io.ByteArrayInputStream
import java.net.URL
import java.security.MessageDigest
import org.fdroid.download.glide.AutoVerifyingInputStream
import org.fdroid.fdroid.toHex
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogTest {
    private val tag = "signed-v1.2.0-abcdef12"
    private val arm = listOf("arm64-v8a", "armeabi-v7a")
    private val file = "app-release-signed.apk"
    private val app = App.Vector

    private fun release(a: App, vararg names: String): JSONObject {
        val assets = JSONArray()
        for (name in names) assets.put(JSONObject().put("name", name).put("size", 23456)
            .put("digest", "sha256:" + "a".repeat(64)).put("state", "uploaded")
            .put("browser_download_url", "${a.releases}/download/$tag/$name"))
        return JSONObject().put("tag_name", tag).put("draft", false).put("prerelease", false)
            .put("published_at", "2026-01-01").put("assets", assets)
    }

    @Test fun signedOnly() {
        val valid = release(app, file)
        val feed = JSONArray().put(release(app,file).put("draft",true))
            .put(release(app,file).put("prerelease",true))
            .put(release(app,file).put("tag_name","v1")).put(release(app,"debug-signed.apk"))
        assertTrue(runCatching { resolve(app, feed, arm) }.isFailure)
        assertEquals(file, resolve(app, feed.put(valid), arm).name)
        assertEquals(9, App.entries.map { it.id }.distinct().size)
    }

    @Test fun rejectsAmbiguityAndForeignRepositories() {
        for (entry in listOf(release(App.Tend,file),release(app,file,file),release(app,"../evil-signed.apk"))) {
            assertTrue(runCatching { resolve(app, JSONArray().put(entry), arm) }.isFailure)
        }
        for (url in listOf("http://github.com/x", "https://github.com.attacker.invalid/a",
                "https://evil@github.com/a","https://github.com:9090/x")) assertFalse(safeEndpoint(URL(url)))
        assertTrue(safeEndpoint(URL("https://release-assets.githubusercontent.com/a")))
    }

    @Test fun splitsAndFlavors() {
        val kori = JSONArray().put(release(App.Kori,"Kori-android-universal-1.2.0-release-signed.apk",
            "Kori-android-arm64-v8a-1.2.0-release-signed.apk"))
        assertTrue(resolve(App.Kori,kori,arm).name.contains("arm64"))
        assertTrue(resolve(App.Kori,kori,listOf("x86")).name.contains("universal"))
        val split = JSONArray().put(release(App.Macro,"app-x86_64-release-signed.apk"))
        assertTrue(runCatching { resolve(App.Macro,split,arm) }.isFailure)
        assertTrue(runCatching { resolve(App.Med,JSONArray().put(release(App.Med,file)),arm) }.isFailure)
        assertTrue(resolve(App.Med,JSONArray().put(release(App.Med,"MedTimer-foss-release-signed.apk")),arm).size>0)
    }

    @Test fun onlyUpgradeMatchingInstalledAppsAutomatically() {
        val old = Identity(app.id, 100, SIGNER, 26, false)
        val next = old.copy(code=101)
        assertTrue(allowed(app,next,null,36,false))
        assertFalse(allowed(app,next,null,36,true))
        assertTrue(allowed(app,next,old,36,true))
        assertFalse(allowed(app,next,old.copy(signer="other"),36,true))
        for (bad in listOf(old,old.copy(code=99),next.copy(signer="other"),next.copy(debug=true),
                next.copy(id=App.Kori.id),next.copy(minSdk=37)))
            assertFalse(allowed(app,bad,old,36,true))
    }

    @Test fun verifiesStreamThroughEof() {
        val bytes = "release".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
        fun read(data: ByteArray, limit: Long) =
            AutoVerifyingInputStream(ByteArrayInputStream(data),hash,limit).readBytes()
        assertArrayEquals(bytes,read(bytes,7))
        assertTrue(runCatching { read(bytes,6) }.isFailure)
        assertTrue(runCatching { read("forged".toByteArray(),7) }.isFailure)
    }
}
