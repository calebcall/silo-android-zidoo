package org.siloserver.silo.tv.zidoo.player

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import org.siloserver.silo.tv.BuildConfig

/** Deliberately local to this TV; never writes a server/profile setting. */
internal object ZidooNativeSettings {
    val playerComponent = ComponentName("com.android.gallery3d", "com.android.gallery3d.app.MovieActivity")
    private const val PREFS = "zidoo_native_player"
    private const val ENABLED = "enabled"

    @Suppress("DEPRECATION")
    fun available(context: Context): Boolean {
        if (!BuildConfig.ZIDOO_DEV) return false
        if (!Build.MODEL.contains("Z9X", ignoreCase = true) &&
            !Build.MANUFACTURER.equals("Zidoo", ignoreCase = true)
        ) return false
        return try {
            val info = context.packageManager.getActivityInfo(playerComponent, 0)
            info.enabled && info.exported && info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0
        } catch (_: Exception) {
            false
        }
    }

    fun enabled(context: Context): Boolean =
        available(context) && (zidooPlayerHost().nativeOnly ||
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ENABLED, true))

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(ENABLED, enabled).apply()
    }
}
