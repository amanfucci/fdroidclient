package io.github.amanfucci.store

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.ComponentName
import android.content.Context
import android.os.Build
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

internal val storeExecutor = Executors.newSingleThreadExecutor()

// Android can stop the old process before it receives the install callback.
class StoreReplaced : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val id = App.Store.id
        context.forget(App.Store)
        context.settings.edit().remove("started.$id").remove("pending.$id").remove("manual.$id").apply()
        context.restoreSchedule()
    }
}

internal fun Context.restoreSchedule() {
    if (!settings.getBoolean("auto", false)) return
    val scheduler = requireNotNull(getSystemService(JobScheduler::class.java))
    if (scheduler.getPendingJob(8001) == null) schedule(true, restoring = true)
}

internal fun Context.schedule(enabled: Boolean, restoring: Boolean = false): Boolean {
    val scheduler = requireNotNull(getSystemService(JobScheduler::class.java))
    if (!enabled) {
        scheduler.cancel(8001)
        settings.edit().putBoolean("auto", false).apply()
        return true
    }
    val job = JobInfo.Builder(8001, ComponentName(this, UpdateJob::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
        .setPeriodic(TimeUnit.HOURS.toMillis(12))
        .setPersisted(true).build()
    val scheduled = scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
    if (!restoring) settings.edit().putBoolean("auto", scheduled).apply()
    return scheduled
}

internal fun Context.remember(asset: Asset) {
    val id = asset.app.id
    val change = settings.edit().putString("release.$id", asset.label).putString("hash.$id", asset.hash)
    if (settings.getString("hash.$id", null) != asset.hash && !settings.contains("session.$id"))
        change.remove("status.$id")
    change.apply()
}

internal fun Context.update(app: App, automatic: Boolean, checkOnly: Boolean = false, progress: (String) -> Unit) {
    val current = installed(app)
    if (app == App.Store) require(current != null)
    if (automatic && (current == null || !settings.getBoolean("auto", false))) return
    if (current != null && (current.signer != SIGNER || current.debug)) {
        progress("Different signing key · skipped")
        return
    }
    if (settings.getInt("session.${app.id}", -1) >= 0) {
        if (checkOnly) return
        if (automatic && System.currentTimeMillis() - settings.getLong("started.${app.id}", 0) < 86400000L) return
        forget(app)
        if (automatic) {
            settings.edit().putString("manual.${app.id}", settings.getString("pending.${app.id}", null))
                .remove("pending.${app.id}").putString("status.${app.id}", "Timed out · retry").apply()
            notifyUser(app, "Installation timed out. Open the store to retry.")
            return
        }
    }
    val target = when {
        app == App.Store -> App.Store
        else -> {
            val catalog = CatalogRepository.cached(this)
            if (catalog != null) catalog.resolveSelection(app)
            else if (settings.getLong("catalogGeneration", 0) == 0L && app.listing == null) app
            else throw CatalogChanged()
        }
    }
    val asset = Releases.latest(target)
    remember(asset)
    if (automatic && settings.getString("manual.${app.id}", null) == asset.hash) return
    if (!checkOnly) settings.edit().remove("manual.${app.id}").apply()
    val key = "version.${app.id}.${asset.hash}"
    val code = asset.code ?: settings.getLong(key, -1)
    val needsUser = checkOnly || (automatic && (Build.VERSION.SDK_INT < 31 || !packageManager.canRequestPackageInstalls()))
    if (current != null && code in 1..current.code) {
        progress("Up to date")
        return
    }
    if (needsUser && code > 0) {
        if (automatic && settings.getString("notified.${app.id}", null) != asset.hash) {
            if (notifyUser(app, "Open the store to install ${asset.label}"))
                settings.edit().putString("notified.${app.id}", asset.hash).apply()
        }
        progress("Update available")
        return
    }
    val file = File.createTempFile("update-", ".apk", cacheDir)
    try {
        require(cacheDir.usableSpace > 2 * asset.size)
        Releases.download(asset, file) { progress("Downloading $it%") }
        progress("Verifying signature…")
        val apk = archive(file)
        require(compatible(app, apk, Build.VERSION.SDK_INT))
        if (asset.code != null) require(archiveMatches(asset, apk))
        settings.edit().putLong(key, apk.code).apply()
        if (current != null && apk.code <= current.code) {
            progress("Up to date")
            return
        }
        if (needsUser) {
            progress("Update available")
            if (automatic) notifyUser(app, "Open the store to install ${asset.label}")
            return
        }
        commit(asset, file, apk, automatic)
    } finally {
        file.delete()
    }
}

class UpdateJob : JobService() {
    private var running: Future<*>? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = storeExecutor.submit {
            var retry = false
            val snapshot = try {
                CatalogRepository.refresh(this)
            } catch (_: Exception) {
                retry = true
                CatalogRepository.cached(this)
            }
            val apps = snapshot?.apps?.filter { CatalogRepository.eligible(it) }
                ?: if (settings.getLong("catalogGeneration", 0) == 0L) App.catalog else emptyList()
            // Install the store last because package replacement may terminate this process.
            for (app in apps + App.Store) {
                if (Thread.currentThread().isInterrupted || !settings.getBoolean("auto", false)) return@submit
                try {
                    update(app, true) { message ->
                        if (!message.startsWith("Downloading"))
                            settings.edit().putString("status.${app.id}", message).apply()
                    }
                } catch (_: Exception) {
                    if (Thread.currentThread().isInterrupted) return@submit
                    settings.edit().putString("status.${app.id}", "Update check failed").apply()
                    retry = true
                }
            }
            settings.edit().putLong("lastAuto", System.currentTimeMillis()).apply()
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel(true)
        return settings.getBoolean("auto", false)
    }
}
