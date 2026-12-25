package dev.heikki.translator

import android.app.Activity
import android.app.LocaleManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels

/**
 * Since API 34 the system no longer sends the TRIM_MEMORY_RUNNING_* levels, so the engine would never be
 * released on current phones. TRIM_MEMORY_BACKGROUND and above still arrive; RUNNING_CRITICAL is kept for older ones.
 */
@Suppress("DEPRECATION")
fun shouldReleaseOnTrim(level: Int): Boolean =
    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND

/**
 * UI language: picked from the system language at first, then switchable in the app (Spanish ⇄ English).
 * API 33+: the system per-app language (also shown in Settings → Apps → Language), which updates every context.
 * Older: kept in prefs and applied by wrapping the activity's and the view model's contexts.
 */
object UiLanguage {
    private const val KEY = "ui_language"

    fun set(activity: Activity, english: Boolean) {
        val tag = if (english) "en" else "es"
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        } else {
            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tag).apply()
            activity.recreate()
        }
    }

    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = base.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return base
        val config = Configuration(base.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag(tag)) }
        return base.createConfigurationContext(config)
    }
}

class MainActivity : ComponentActivity() {
    private val viewModel: TranslatorViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        setContent { TranslatorTheme { TranslatorScreen(viewModel) } }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setOnScreen(true)
    }

    override fun onStop() {
        viewModel.setOnScreen(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Voices may have been installed and the volume changed while away.
        viewModel.refreshLanguage()
        viewModel.refreshDevice()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (shouldReleaseOnTrim(level)) viewModel.releaseIfIdle()
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        super.onLowMemory()
        viewModel.releaseIfIdle()
    }
}
