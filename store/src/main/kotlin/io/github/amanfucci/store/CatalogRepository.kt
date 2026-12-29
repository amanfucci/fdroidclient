package io.github.amanfucci.store

import android.content.Context
import android.os.Build
import android.util.AtomicFile
import java.io.File

private const val INDEX = "https://raw.githubusercontent.com/amanfucci/fdroidclient/store-catalog/catalog.json"

// Disk, network and signature work is serialized on storeExecutor. Only immutable snapshots
// are shared with the UI. Never replace a verified list with a failed or partial fetch.
internal object CatalogRepository {
    @Volatile private var saved: Snapshot? = null
    val current get() = saved?.takeIf { now() - it.generated in -3600L..CATALOG_LIFETIME }

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "catalog-v1.json"))
    private fun now() = System.currentTimeMillis() / 1000

    fun cached(context: Context): Snapshot? {
        current?.let { return it }
        return runCatching {
            val text = file(context).readFully().toString(Charsets.UTF_8)
            verifyCatalog(text, now(), context.settings.getLong("catalogGeneration", 0)).also { saved = it }
        }.getOrNull()
    }

    fun refresh(context: Context): Snapshot {
        val previous = cached(context)
        val data = Releases.metadata(INDEX)
        val floor = maxOf(previous?.generated ?: 0L, context.settings.getLong("catalogGeneration", 0))
        val next = verifyCatalog(data, now(), floor)
        if (previous != null && previous.generated == next.generated) return previous
        val disk = file(context)
        val output = disk.startWrite()
        try {
            output.write(data.toByteArray())
            disk.finishWrite(output)
        } catch (e: Exception) {
            disk.failWrite(output)
            throw e
        }
        saved = next
        context.settings.edit().putLong("catalogGeneration", next.generated).apply()
        return next
    }

    fun eligible(app: App) = app.listing?.asset(app, Build.SUPPORTED_ABIS.toList(), Build.VERSION.SDK_INT) != null
}
