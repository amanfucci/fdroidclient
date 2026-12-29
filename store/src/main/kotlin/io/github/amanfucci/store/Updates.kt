package io.github.amanfucci.store

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

internal val storeExecutor = Executors.newSingleThreadExecutor()

internal fun Context.schedule(enabled: Boolean): Boolean {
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
    settings.edit().putBoolean("auto", scheduled).apply()
    return scheduled
}

internal fun Context.update(app: App, automatic: Boolean, progress: (String) -> Unit) {
    val current = installed(app)
    if (automatic && (current == null || !settings.getBoolean("auto", false))) return
    if (current != null && (current.signer != SIGNER || current.debug)) {
        progress("Different signing key · skipped")
        return
    }
    if (settings.getInt("session.${app.id}", -1) >= 0) {
        if (automatic && System.currentTimeMillis() - settings.getLong("started.${app.id}", 0) < 86400000L) return
        forget(app)
        if (automatic) {
            settings.edit().putBoolean("manual.${app.id}", true).apply()
            notifyUser(app, "Installation timed out. Open the store to retry.")
            return
        }
    }
    if (automatic && settings.getBoolean("manual.${app.id}", false)) return
    if (!automatic) settings.edit().remove("manual.${app.id}").apply()
    progress("Checking release…")
    val asset = Releases.latest(app)
    val key = "version.${app.id}.${asset.hash}"
    val code = settings.getLong(key, -1)
    settings.edit().putString("release.${app.id}", asset.label).apply()
    if (current != null && code in 1..current.code) {
        progress("Up to date")
        return
    }
    val file = File.createTempFile("update-", ".apk", cacheDir)
    try {
        require(cacheDir.usableSpace > 2 * asset.size)
        Releases.download(asset, file) { progress("Downloading $it%") }
        progress("Verifying signature…")
        val apk = archive(file)
        require(allowed(app, apk, null, Build.VERSION.SDK_INT, false))
        settings.edit().putLong(key, apk.code).apply()
        if (current != null && apk.code <= current.code) {
            progress("Up to date")
            return
        }
        if (automatic && (Build.VERSION.SDK_INT < 31 || !packageManager.canRequestPackageInstalls())) {
            progress("Update available")
            notifyUser(app, "Open the store to install ${asset.label}")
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
            for (app in App.entries) {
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
