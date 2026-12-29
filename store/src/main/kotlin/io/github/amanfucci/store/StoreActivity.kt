package io.github.amanfucci.store

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Future

class StoreActivity : Activity(), SharedPreferences.OnSharedPreferenceChangeListener {
    companion object {
        internal var visible: StoreActivity? = null
            private set
    }

    private val ink = Color.rgb(24, 45, 40)
    private val muted = Color.rgb(78, 99, 91)
    private val green = Color.rgb(0, 101, 82)
    private val lime = Color.rgb(205, 248, 155)
    private val rows = mutableMapOf<App, Pair<TextView, Button>>()
    private val tasks = mutableMapOf<App, Future<*>>()
    private val activity = mutableMapOf<App, String>()
    private lateinit var summary: TextView
    private lateinit var automatic: Switch
    private lateinit var refresh: Button
    private lateinit var storeStatus: TextView
    private lateinit var storeButton: Button
    private val storeVersion by lazy { packageManager.getPackageInfo(packageName, 0).versionName }
    private var requested: App? = null
    private var enableAfterPermission = false
    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.dp.toFloat()
    }

    private fun panel(horizontal: Boolean = false) = LinearLayout(this).apply {
        orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun label(value: String, size: Int, color: Int = ink, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value
        isAllCaps = false
        textSize = 14f
        setTextColor(green)
        background = rounded(Color.rgb(226, 242, 232), 18)
        minHeight = 46.dp
        minimumHeight = 46.dp
        setPadding(12.dp, 0, 12.dp, 0)
        setOnClickListener { action() }
    }

    private fun LinearLayout.block(child: View, space: Int = 0) {
        addView(child, LinearLayout.LayoutParams(-1, -2).apply { topMargin = space.dp })
    }

    private fun LinearLayout.grow(child: View) {
        addView(child, LinearLayout.LayoutParams(0, -2, 1f))
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        restoreSchedule()
        val feed = panel()
        val scroll = ScrollView(this).apply { addView(feed) }
        feed.setPadding(18.dp, 24.dp, 18.dp, 32.dp)
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(scroll)
        val header = panel().apply {
            background = rounded(ink, 26)
            setPadding(20.dp, 22.dp, 20.dp, 22.dp)
        }
        header.block(label("AMANFUCCI    /    ANDROID", 12, lime, true))
        header.block(label("App store", 32, Color.WHITE, true), 4)
        summary = label("", 14, Color.WHITE)
        header.block(summary, 4)
        automatic = Switch(this).apply {
            text = "Automatic updates"
            textSize = 17f
            minHeight = 52.dp
            setTextColor(Color.WHITE)
            isChecked = settings.getBoolean("auto", false)
            setOnClickListener {
                if (!isChecked) schedule(false)
                else if (packageManager.canRequestPackageInstalls()) enable()
                else {
                    isChecked = false
                    enableAfterPermission = true
                    permission()
                }
            }
        }
        header.block(automatic, 12)
        header.block(label("Checks this store and installed apps twice daily on unmetered networks. Android may ask you to confirm.", 13, Color.WHITE))
        storeStatus = label("", 13, lime)
        header.block(storeStatus, 14)
        storeButton = button("Check for store updates") {
            val install = settings.getString("status.${App.Store.id}", null) == "Update available" ||
                settings.contains("session.${App.Store.id}")
            select(App.Store, checkOnly = !install)
        }
        header.block(storeButton, 8)
        feed.block(header)
        val strip = panel(true)
        strip.grow(label("All apps", 21, ink, true))
        refresh = button("Refresh") { reload() }
        strip.addView(refresh)
        feed.block(strip, 20)
        App.catalog.forEach { app ->
            val row = panel(true).apply {
                background = rounded(Color.WHITE, 20)
                setPadding(12.dp, 14.dp, 12.dp, 14.dp)
            }
            val color = listOf(0xffe6f4ce, 0xffe1e9fa, 0xffffe7cd, 0xffe7e2fb)[app.ordinal % 4].toInt()
            row.addView(label(app.title.take(1), 22, ink, true).apply {
                gravity = Gravity.CENTER
                background = rounded(color, 14)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, 44.dp, 44.dp)
            val info = panel().apply { setPadding(12.dp, 0, 8.dp, 0) }
            info.block(label(app.title, 16, ink, true))
            info.block(label(app.category, 13, muted), 2)
            val status = label("", 12, green)
            info.block(status, 3)
            row.grow(info)
            val action = button("Install") { select(app) }
            row.addView(action)
            rows[app] = status to action
            feed.block(row, 10)
        }
        feed.block(label("Only signed releases from github.com/amanfucci. Each APK is checked against its package and signing certificate. Apps signed by someone else are left untouched.", 13, muted), 18)
        feed.block(button("Source & licenses") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/amanfucci/fdroidclient/tree/master/store")))
        }, 12)
        if (System.currentTimeMillis() - settings.getLong("catalog", 0) > 3600000L) reload()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun permission() {
        toast("Allow Amanfucci Store to install apps, then return here.")
        runCatching { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
            .onFailure { toast("Open Android settings and allow installs from this app.") }
    }

    private fun enable() {
        automatic.isChecked = schedule(true)
        if (!automatic.isChecked) toast("Android could not schedule updates.")
        if (Build.VERSION.SDK_INT >= 33 && !requireNotNull(getSystemService(NotificationManager::class.java)).areNotificationsEnabled())
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onResume() {
        super.onResume()
        visible = this
        settings.registerOnSharedPreferenceChangeListener(this)
        val app = requested
        requested = null
        val pending = enableAfterPermission
        enableAfterPermission = false
        if (packageManager.canRequestPackageInstalls()) {
            if (pending) enable()
            if (app != null) select(app)
        }
        render()
    }

    override fun onPause() {
        visible = null
        settings.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) = render()

    private fun render() {
        val store = App.Store
        val status = activity[store] ?: settings.getString("status.${store.id}", null)
        val available = settings.getString("release.${store.id}", null)
        val message = if (status == "Update available" && available != null) "v$available available" else status
        storeStatus.text = listOfNotNull("Store v$storeVersion", message).joinToString(" · ")
        storeButton.text = when {
            store in tasks -> "Cancel"
            settings.contains("session.${store.id}") -> "Retry store update"
            status == "Update available" -> "Install store update"
            else -> "Check for store updates"
        }
        var count = 0
        for ((app, views) in rows) {
            val (line, button) = views
            val installed = installed(app)
            val incompatible = installed != null && (installed.signer != SIGNER || installed.debug)
            if (installed != null) count++
            val release = settings.getString("release.${app.id}", null)
            val status = settings.getString("status.${app.id}", null)
            line.text = when {
                incompatible -> "Different signing key"
                app in activity -> activity[app]
                installed == null && status in listOf("Installed", "Up to date") -> release ?: "Ready to install"
                else -> listOfNotNull(release?.let { "v$it" }, status).joinToString(" · ").ifEmpty { "Signed GitHub builds" }
            }
            button.text = when {
                app in tasks -> "Cancel"
                incompatible -> "Skipped"
                settings.contains("session.${app.id}") -> "Retry"
                installed == null -> "Install"
                else -> "Update"
            }
            button.isEnabled = !incompatible
            button.contentDescription = "${button.text} ${app.title}"
        }
        val checked = settings.getLong("lastAuto", 0)
        summary.text = "$count installed   ·   ${rows.size} available" +
            if (checked > 0) "\nLast check ${DateUtils.getRelativeTimeSpanString(checked)}" else ""
    }

    private fun reload() {
        refresh.isEnabled = false
        refresh.text = "Checking…"
        val context = applicationContext
        storeExecutor.submit {
            var failed = false
            for (app in App.catalog) {
                try {
                    val asset = Releases.latest(app)
                    context.remember(asset)
                } catch (_: Exception) {
                    failed = true
                }
            }
            if (!failed) context.settings.edit().putLong("catalog", System.currentTimeMillis()).apply()
            runOnUiThread {
                if (!isDestroyed) {
                    refresh.isEnabled = true
                    refresh.text = "Refresh"
                    if (failed) toast("Some releases could not be refreshed. Try again later.")
                }
            }
        }
    }

    private fun select(app: App, checkOnly: Boolean = false) {
        tasks.remove(app)?.let {
            it.cancel(true)
            activity.remove(app)
            render()
            return
        }
        if (!checkOnly && !packageManager.canRequestPackageInstalls()) {
            requested = app
            permission()
            return
        }
        val context = applicationContext
        activity[app] = "Queued"
        tasks[app] = storeExecutor.submit {
            try {
                context.update(app, false, checkOnly) { message ->
                    runOnUiThread { if (app in tasks) { activity[app] = message; render() } }
                    if (message == "Up to date" || message == "Update available" || message.startsWith("Different signing key"))
                        context.settings.edit().putString("status.${app.id}", message).apply()
                }
            } catch (e: Exception) {
                val reason = when (e) {
                    is RateLimited -> "GitHub limit · retry later"
                    is IllegalArgumentException -> "Check APK, storage or permission"
                    else -> "Download failed · retry"
                }
                if (!Thread.currentThread().isInterrupted)
                    context.settings.edit().putString("status.${app.id}", reason).apply()
            } finally {
                runOnUiThread {
                    tasks.remove(app)
                    activity.remove(app)
                    if (!isDestroyed) render()
                }
            }
        }
        render()
    }
}
