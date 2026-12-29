package io.github.amanfucci.store

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.graphics.Color
import android.widget.ImageView
import java.util.Base64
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
    private lateinit var list: LinearLayout
    private lateinit var catalogInfo: TextView
    private var displayed: Snapshot? = null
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
        catalogInfo = label("", 13, muted)
        feed.block(catalogInfo, 6)
        list = panel()
        feed.block(list)
        feed.block(label("Only signed releases from github.com/amanfucci. Each APK is checked against its package and signing certificate. Apps signed by someone else are left untouched.", 13, muted), 18)
        feed.block(button("Source & licenses") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/amanfucci/fdroidclient/tree/master/store")))
        }, 12)
        showCatalog(CatalogRepository.current)
        reload(force = false)
    }

    private fun showCatalog(snapshot: Snapshot?) {
        displayed = snapshot
        list.removeAllViews()
        rows.clear()
        catalogInfo.text = if (snapshot == null) "Built-in list" else
            "Verified catalog · ${DateUtils.getRelativeTimeSpanString(snapshot.generated * 1000L)}"
        val apps = snapshot?.apps ?: App.catalog
        apps.forEachIndexed { index, app ->
            val row = panel(true).apply {
                background = rounded(Color.WHITE, 20)
                setPadding(12.dp, 14.dp, 12.dp, 14.dp)
            }
            val color = listOf(0xffe6f4ce, 0xffe1e9fa, 0xffffe7cd, 0xffe7e2fb)[index % 4].toInt()
            val icon = if (app.icon.isBlank()) null else runCatching {
                val data = Base64.getDecoder().decode(app.icon)
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, options)
                require(options.outMimeType == "image/png" && options.outHeight in 1..96 && options.outWidth in 1..96)
                BitmapFactory.decodeByteArray(data, 0, data.size)
            }.getOrNull()
            if (icon != null) row.addView(ImageView(this).apply {
                setImageBitmap(icon)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, 44.dp, 44.dp)
            else row.addView(label(app.title.take(1), 22, ink, true).apply {
                gravity = Gravity.CENTER
                background = rounded(color, 14)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, 44.dp, 44.dp)
            val info = panel().apply { setPadding(12.dp, 0, 8.dp, 0) }
            info.block(label(app.title, 16, ink, true))
            info.block(label(app.category, 13, muted).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, 2)
            val status = label("", 12, green)
            info.block(status, 3)
            row.grow(info)
            val action = button("Install") { select(app) }
            row.addView(action)
            rows[app] = status to action
            list.block(row, 10)
        }
        render()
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
        val snapshot = CatalogRepository.current
        if (snapshot !== displayed) {
            showCatalog(snapshot)
            return
        }
        val unavailable = snapshot == null && settings.getLong("catalogGeneration", 0L) != 0L
        if (unavailable) catalogInfo.text = "Refresh required · saved catalog unavailable"
        var count = 0
        for ((app, views) in rows) {
            val (line, button) = views
            val installed = installed(app)
            val incompatible = installed != null && (installed.signer != SIGNER || installed.debug)
            if (installed != null) count++
            val variant = app.listing?.asset(app, Build.SUPPORTED_ABIS.toList(), Build.VERSION.SDK_INT)
            val unsupported = app.listing != null && variant == null
            val release = app.listing?.version ?: settings.getString("release.${app.id}", null)
            val status = settings.getString("status.${app.id}", null)?.takeIf {
                variant == null || variant.hash == settings.getString("hash.${app.id}", null)
            }
            line.text = when {
                unavailable -> "Refresh required"
                unsupported -> "Incompatible device"
                incompatible -> "Different signing key"
                app in activity -> activity[app]
                installed == null && status in listOf("Installed", "Up to date") -> release ?: "Ready to install"
                else -> listOfNotNull(release?.let { "v" + it.removePrefix("v") }, status).joinToString(" · ").ifEmpty { "Signed GitHub builds" }
            }
            button.text = when {
                app in tasks -> "Cancel"
                incompatible || unsupported -> "Skipped"
                settings.contains("session.${app.id}") -> "Retry"
                installed == null -> "Install"
                else -> "Update"
            }
            button.isEnabled = !incompatible && !unsupported && !unavailable
            button.contentDescription = "${button.text} ${app.title}"
        }
        val checked = settings.getLong("lastAuto", 0)
        summary.text = "$count installed   ·   ${rows.size} available" +
            if (checked > 0) "\nLast check ${DateUtils.getRelativeTimeSpanString(checked)}" else ""
    }

    private fun reload(force: Boolean = true) {
        refresh.isEnabled = false
        refresh.text = "Checking…"
        val context = applicationContext
        storeExecutor.submit {
            val cached = CatalogRepository.cached(context)
            if (cached != null) runOnUiThread { if (!isDestroyed && displayed !== cached) showCatalog(cached) }
            val due = System.currentTimeMillis() - context.settings.getLong("indexChecked", 0L) !in 0..3600000L
            val failed = if (force || cached == null || due) runCatching {
                CatalogRepository.refresh(context)
                context.settings.edit().putLong("indexChecked", System.currentTimeMillis()).apply()
            }.isFailure else false
            runOnUiThread {
                if (!isDestroyed) {
                    refresh.isEnabled = true
                    refresh.text = "Refresh"
                    render()
                    if (failed) catalogInfo.text = when {
                        displayed != null -> "Couldn’t refresh · showing saved catalog"
                        settings.getLong("catalogGeneration", 0) > 0 -> "Refresh required · saved catalog unavailable"
                        else -> "Couldn’t refresh · built-in list"
                    } else displayed?.let {
                        catalogInfo.text = "Verified catalog · ${DateUtils.getRelativeTimeSpanString(it.generated * 1000L)}"
                    }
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
                    runOnUiThread {
                        if (app in tasks) {
                            activity[app] = message
                            if (app == App.Store) storeStatus.text = "Store v$storeVersion · $message"
                            else rows[app]?.first?.text = message
                        }
                    }
                    if (message == "Up to date" || message == "Update available" || message.startsWith("Different signing key"))
                        context.settings.edit().putString("status.${app.id}", message).apply()
                }
            } catch (e: Exception) {
                val reason = when (e) {
                    is CatalogChanged -> "Catalog changed · refresh"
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
