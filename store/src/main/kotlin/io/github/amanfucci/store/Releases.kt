package io.github.amanfucci.store

import android.os.Build
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.fdroid.download.glide.AutoVerifyingInputStream
import org.json.JSONArray

internal class RateLimited : IOException()

internal object Releases {
    private fun <T> read(address: String, handle: (InputStream) -> T): T {
        var url = URL(address)
        repeat(5) {
            require(safeEndpoint(url))
            val connection = url.openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("User-Agent", "Amanfucci-Store/1.2")
                connection.setRequestProperty("Accept-Encoding", "identity")
                when (connection.responseCode) {
                    200 -> return connection.inputStream.use(handle)
                    301, 302, 303, 307, 308 ->
                        url = URL(url, connection.getHeaderField("Location") ?: throw IOException())
                    403, 429 -> throw RateLimited()
                    else -> throw IOException()
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    private fun check(deadline: Long) {
        if (Thread.currentThread().isInterrupted || SystemClock.elapsedRealtime() > deadline)
            throw InterruptedIOException()
    }

    fun metadata(url: String): String {
        val deadline = SystemClock.elapsedRealtime() + 45_000
        return read(url) { input ->
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            while (true) {
                check(deadline)
                val n = input.read(buffer)
                if (n < 0) break
                if (bytes.size() + n > 2_097_152) throw IOException()
                bytes.write(buffer, 0, n)
            }
            bytes.toString("UTF-8")
        }
    }

    fun latest(app: App): Asset {
        val listing = app.listing
        if (listing != null) {
            require(listing.generated >= System.currentTimeMillis() / 1000 - CATALOG_LIFETIME)
            return listing.asset(app, Build.SUPPORTED_ABIS.toList(), Build.VERSION.SDK_INT)
                ?: throw IOException("No compatible variant")
        }
        return resolve(app, JSONArray(metadata(app.api)), Build.SUPPORTED_ABIS.toList())
    }

    fun download(asset: Asset, file: File, progress: (Int) -> Unit) {
        val deadline = SystemClock.elapsedRealtime() + 360_000
        var total = 0L
        var percent = -1
        read(asset.url) { source ->
            val input = AutoVerifyingInputStream(source, asset.hash, asset.size)
            val buffer = ByteArray(65536)
            file.outputStream().use { out ->
                while (true) {
                    check(deadline)
                    val n = input.read(buffer, 0, buffer.size)
                    if (n < 0) break // Reading through EOF triggers F-Droid's hash verification.
                    out.write(buffer, 0, n)
                    total += n
                    val next = (100 * total / asset.size).toInt()
                    if (next != percent) {
                        percent = next
                        progress(next)
                    }
                }
            }
        }
        if (total != asset.size) throw IOException("Size mismatch")
    }
}
