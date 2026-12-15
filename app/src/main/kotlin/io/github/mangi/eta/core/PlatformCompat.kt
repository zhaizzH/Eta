package io.github.mangi.eta.core

import android.Manifest
import android.app.AlarmManager
import android.content.ComponentName
import android.content.pm.PackageInfo
import android.content.pm.InstallSourceInfo
import android.content.Intent
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.LocaleList
import java.util.Locale

/**
 * Android 10（API 29）兼容层。
 *
 * 上游以 API 34 为最低版本，直接调用高版本接口会在低版本抛 [NoSuchMethodError]。
 * 这里把降级判定集中到一处，避免各调用点重复写版本判断。
 */
object PlatformCompat {

    /**
     * 是否持有"所有文件访问"能力。
     *
     * API 30 起由 [Environment.isExternalStorageManager] 判定；API 29 及以下
     * 不存在该接口，等价能力来自 `READ/WRITE_EXTERNAL_STORAGE` 运行时授权。
     */
    fun hasAllFilesAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager()
        }
        return context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

    /**
     * 读取应用信息。API 33 起标志位改为 `ApplicationInfoFlags` 类型，
     * 低版本仍使用整型标志位的旧重载。
     */
    fun applicationInfo(
        packageManager: PackageManager,
        packageName: String,
        flags: Long,
    ): ApplicationInfo {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return packageManager.getApplicationInfo(
                packageName,
                PackageManager.ApplicationInfoFlags.of(flags),
            )
        }
        @Suppress("DEPRECATION")
        return packageManager.getApplicationInfo(packageName, flags.toInt())
    }

    /** 读取服务信息，版本差异同 [applicationInfo]。 */
    fun serviceInfo(
        packageManager: PackageManager,
        component: ComponentName,
        flags: Long,
    ): ServiceInfo {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return packageManager.getServiceInfo(
                component,
                PackageManager.ComponentInfoFlags.of(flags),
            )
        }
        @Suppress("DEPRECATION")
        return packageManager.getServiceInfo(component, flags.toInt())
    }

    /** 读取包信息，版本差异同 [applicationInfo]。 */
    fun packageInfo(
        packageManager: PackageManager,
        packageName: String,
        flags: Long,
    ): PackageInfo {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags))
        }
        @Suppress("DEPRECATION")
        return packageManager.getPackageInfo(packageName, flags.toInt())
    }

    /** 查询可处理意图的服务，版本差异同 [applicationInfo]。 */
    fun queryIntentServices(
        packageManager: PackageManager,
        intent: Intent,
        flags: Long,
    ): List<ResolveInfo> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return packageManager.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(flags))
        }
        @Suppress("DEPRECATION")
        return packageManager.queryIntentServices(intent, flags.toInt())
    }

    /** 查询可处理意图的 Activity，版本差异同 [applicationInfo]。 */
    fun queryIntentActivities(
        packageManager: PackageManager,
        intent: Intent,
        flags: Long,
    ): List<ResolveInfo> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(flags))
        }
        @Suppress("DEPRECATION")
        return packageManager.queryIntentActivities(intent, flags.toInt())
    }

    /**
     * 读取安装来源信息。
     *
     * [PackageManager.getInstallSourceInfo] 自 API 30 才存在；更低版本没有该结构，
     * 返回 null，由调用方按"来源未知"处理。
     */
    fun installSourceInfo(packageManager: PackageManager, packageName: String): InstallSourceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching { packageManager.getInstallSourceInfo(packageName) }.getOrNull()
    }

    /**
     * 是否允许设置精确闹钟。
     *
     * [AlarmManager.canScheduleExactAlarms] 自 API 31 才存在；更早版本对精确闹钟
     * 没有这项用户授权开关，等价于始终允许。
     */
    fun canScheduleExactAlarms(alarmManager: AlarmManager?): Boolean {
        if (alarmManager == null) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return alarmManager.canScheduleExactAlarms()
        }
        return true
    }

    /**
     * 语言与书写系统是否匹配。
     *
     * [LocaleList.matchesLanguageAndScript] 自 API 33 才存在；低版本按语言码比较，
     * 足以区分本项目支持的 en、zh-Hans、zh-Hant 三档。
     */
    fun matchesLanguageAndScript(candidate: Locale, target: Locale): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return LocaleList.matchesLanguageAndScript(candidate, target)
        }
        if (candidate.language != target.language) return false
        if (candidate.language != "zh") return true
        return scriptOf(candidate) == scriptOf(target)
    }

    private fun scriptOf(locale: Locale): String {
        val script = locale.script
        if (script.isNotEmpty()) return script.lowercase()
        return when (locale.country.uppercase()) {
            "TW", "HK", "MO" -> "hant"
            else -> "hans"
        }
    }
    /**
     * 注册广播接收器。
     *
     * 带 flags 的重载自 API 33 才有；低版本调用它会抛 NoSuchMethodError，
     * 而该错误不属于 RuntimeException，调用方的 runCatching 也接不住。
     * 低版本按旧语义注册：带 permission 的接收器已受保护，未带的等价于导出。
     */
    fun registerReceiver(
        context: Context,
        receiver: android.content.BroadcastReceiver,
        filter: android.content.IntentFilter,
        permission: String?,
        scheduler: android.os.Handler?,
        exported: Boolean,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(
                receiver,
                filter,
                permission,
                scheduler,
                if (exported) Context.RECEIVER_EXPORTED else Context.RECEIVER_NOT_EXPORTED,
            )
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter, permission, scheduler)
        }
    }
}