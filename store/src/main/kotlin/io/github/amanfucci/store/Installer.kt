package io.github.amanfucci.store

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.security.MessageDigest
import org.fdroid.fdroid.toHex

internal val Context.settings get() = getSharedPreferences("store", Context.MODE_PRIVATE)
private val flags get() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

@Suppress("DEPRECATION")
private fun PackageInfo.identity(): Identity {
    val certificates = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    val signer = certificates?.singleOrNull()?.let {
        MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHex()
    }.orEmpty()
    val info = requireNotNull(applicationInfo)
    val version = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
    return Identity(packageName, version, signer, info.minSdkVersion, info.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
}

internal fun Context.installed(app: App): Identity? = try {
    packageManager.getPackageInfo(app.id, flags).identity()
} catch (_: PackageManager.NameNotFoundException) {
    null
}

internal fun Context.archive(file: File): Identity =
    requireNotNull(packageManager.getPackageArchiveInfo(file.absolutePath, flags)).identity()

// Adapted from the fork's SessionInstallManager. Only Android can grant unattended installation.
internal fun Context.commit(asset: Asset, file: File, apk: Identity, automatic: Boolean) {
    val app = asset.app
    val current = installed(app)
    val sdk = Build.VERSION.SDK_INT
    require(allowed(app, apk, current, sdk, automatic))
    require(packageManager.canRequestPackageInstalls())
    val installer = packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
    params.setAppPackageName(app.id)
    params.setSize(asset.size)
    if (sdk >= 31) {
        params.setRequireUserAction(
            if (automatic) PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
            else PackageInstaller.SessionParams.USER_ACTION_REQUIRED
        )
    }
    val sessionId = installer.createSession(params)
    try {
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, asset.size).use { output ->
                file.inputStream().use { require(it.copyTo(output) == asset.size) }
                session.fsync(output)
            }
            val result = Intent(this, InstallResult::class.java).setAction("install.$sessionId")
            val mutable = if (sdk >= 31) PendingIntent.FLAG_MUTABLE else 0
            val callback = PendingIntent.getBroadcast(this, sessionId, result, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
            require(!Thread.currentThread().isInterrupted)
            if (automatic) require(settings.getBoolean("auto", false) && installed(app) == current)
            require(settings.edit().putInt("session.${app.id}", sessionId)
                .putString("installTitle.${app.id}", app.title)
                .putString("pending.${app.id}", asset.hash)
                .putLong("started.${app.id}", System.currentTimeMillis())
                .putString("status.${app.id}", "Waiting for Android").commit())
            session.commit(callback.intentSender)
        }
    } catch (failure: Exception) {
        runCatching { installer.abandonSession(sessionId) }
        settings.edit().remove("session.${app.id}").apply()
        throw failure
    }
}

internal fun Context.forget(app: App) {
    val id = settings.getInt("session.${app.id}", -1)
    if (id >= 0) runCatching { packageManager.packageInstaller.abandonSession(id) }
    settings.edit().remove("session.${app.id}").remove("status.${app.id}").apply()
    requireNotNull(getSystemService(NotificationManager::class.java)).cancel(app.id, 1)
}

internal fun Context.notifyUser(app: App, message: String, prompt: Intent? = null): Boolean {
    val manager = requireNotNull(getSystemService(NotificationManager::class.java))
    if (!manager.areNotificationsEnabled()) return false
    val channel = "updates"
    manager.createNotificationChannel(NotificationChannel(channel, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
    val target = (prompt ?: Intent(this, StoreActivity::class.java)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val action = PendingIntent.getActivity(this, app.id.hashCode(), target, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val notification = Notification.Builder(this, channel).setSmallIcon(R.drawable.notify)
        .setContentTitle(app.title).setContentText(message).setContentIntent(action).setAutoCancel(true).build()
    manager.notify(app.id, 1, notification)
    return true
}

class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (session < 0 || intent.action != "install.$session") return
        val prefs = context.settings
        // The process may restart or the app may leave the feed before Android replies.
        val id = prefs.all.entries.singleOrNull { it.key.startsWith("session.") && it.value == session }
            ?.key?.removePrefix("session.") ?: return
        val app = App.entries.firstOrNull { it.id == id }
            ?: App(prefs.getString("installTitle.$id", null) ?: id, "", id, "")
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val prompt = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            prefs.edit().putString("status.${app.id}", "Confirm in Android or retry").apply()
            if (prompt != null) {
                val screen = StoreActivity.visible
                if (screen != null && runCatching { screen.startActivity(prompt) }.isSuccess) return
                context.notifyUser(app, "Tap to confirm installation", prompt)
            }
            return
        }
        val message = when (status) {
            PackageInstaller.STATUS_SUCCESS -> "Installed"
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Cancelled · tap to retry"
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Free up space and retry"
            else -> "Installation failed · retry"
        }
        val skipped = if (status == PackageInstaller.STATUS_SUCCESS) null else prefs.getString("pending.${app.id}", null)
        prefs.edit().remove("session.${app.id}").remove("pending.${app.id}")
            .putString("status.${app.id}", message).putString("manual.${app.id}", skipped).apply()
        requireNotNull(context.getSystemService(NotificationManager::class.java)).cancel(app.id, 1)
        if (StoreActivity.visible == null) context.notifyUser(app, message)
    }
}
