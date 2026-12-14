package io.github.mangi.eta.data.repository

import android.app.LocaleConfig
import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import java.util.Locale

class LanguageSettingsRepository(context: Context) {
    private val appContext = context.applicationContext

    /** 每应用语言设置自 API 33 才由系统提供，低版本为 null。 */
    private val localeManager: LocaleManager? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        appContext.getSystemService(LocaleManager::class.java)
    } else {
        null
    }

    val supportedLocales: List<Locale> = readSupportedLocales()

    private fun readSupportedLocales(): List<Locale> {
        // 低版本没有 LocaleConfig，按构建期声明的语言过滤清单给出等价集合。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return FALLBACK_LOCALES
        }
        val configured = LocaleConfig(appContext).supportedLocales ?: return FALLBACK_LOCALES
        return List(configured.size()) { configured[it] }
    }

    fun selectedLocale(): Locale? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val manager = localeManager ?: return null
        return manager.applicationLocales
            .takeIf { !it.isEmpty }
            ?.get(0)
    }

    fun selectLocale(locale: Locale?) {
        require(locale == null || locale in supportedLocales)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val manager = localeManager ?: return
        val locales = if (locale == null) LocaleList.getEmptyLocaleList() else LocaleList(locale)
        // 系统统一保存应用语言并分发配置变更，避免与系统设置形成两份偏好。
        if (manager.applicationLocales != locales) {
            manager.applicationLocales = locales
        }
    }

    private companion object {
        /** 与 build.gradle.kts 的 localeFilters 保持一致。 */
        val FALLBACK_LOCALES = listOf(
            Locale.ENGLISH,
            Locale.forLanguageTag("zh-Hans"),
            Locale.forLanguageTag("zh-Hant"),
        )
    }
}
