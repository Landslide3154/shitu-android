package com.landslide.shitu.ui

import android.content.Context

/**
 * 首次使用引导里「只问一次」的标记。
 *
 * 统一放一个 SharedPreferences，免得通知权限、相册权限各写一套键名；
 * 用户没授权时系统设置里随时能补，这里只负责别每次打开都弹。
 */
object OnboardingPrefs {
    private const val PREFS = "onboarding"
    private const val KEY_NOTIFY_ASKED = "notify_asked"
    private const val KEY_MEDIA_ASKED = "media_asked"

    fun notifyAsked(context: Context): Boolean = prefs(context).getBoolean(KEY_NOTIFY_ASKED, false)

    fun markNotifyAsked(context: Context) {
        prefs(context).edit().putBoolean(KEY_NOTIFY_ASKED, true).apply()
    }

    fun mediaAsked(context: Context): Boolean = prefs(context).getBoolean(KEY_MEDIA_ASKED, false)

    fun markMediaAsked(context: Context) {
        prefs(context).edit().putBoolean(KEY_MEDIA_ASKED, true).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
