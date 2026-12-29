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
import java.io.File
import java.util.Locale

/**
 * 公共目录（共享存储）访问能力，同时表示用户点击授权入口后应走的流程。
 */
internal enum class PublicStorageAccess {
    /** 已授权，普通应用进程可直接读写公共目录。 */
    GRANTED,

    /** 运行时权限已给，但旧版存储模式未生效，公共目录仍被系统隔离。 */
    RESTRICTED,

    /** 尚未授权，可再次弹出运行时授权框（仅 Android 10）。 */
    RUNTIME_REQUEST,

    /** 尚未授权，系统不再弹窗，只能引导到应用详情页。 */
    APP_DETAILS,

    /** 尚未授权，需要打开系统的"所有文件访问"设置页（Android 11 起）。 */
    ALL_FILES_SETTINGS,
}

/**
 * 公共目录授权的版本分流与结果判定。
 *
 * Android 11 起只有"所有文件访问"特殊授权；Android 10 走运行时读写权限，并需确认旧版存储模式
 * 确实生效，否则即使已经给过权限，公共目录仍被隔离，此时应说明原因而不是循环申请。
 */
internal fun resolvePublicStorageAccess(
    sdkInt: Int,
    runtimeGranted: Boolean,
    legacyStorageActive: Boolean,
    publicStorageReadable: Boolean,
    allFilesManager: Boolean,
    canRequestAgain: Boolean,
    publicStorageWritable: Boolean = publicStorageReadable,
): PublicStorageAccess {
    if (sdkInt >= Build.VERSION_CODES.R) {
        return if (allFilesManager) PublicStorageAccess.GRANTED else PublicStorageAccess.ALL_FILES_SETTINGS
    }
    return when {
        !runtimeGranted && canRequestAgain -> PublicStorageAccess.RUNTIME_REQUEST
        !runtimeGranted -> PublicStorageAccess.APP_DETAILS
        !legacyStorageActive || !publicStorageReadable || !publicStorageWritable -> PublicStorageAccess.RESTRICTED
        else -> PublicStorageAccess.GRANTED
    }
}

/**
 * Android 10（API 29）兼容层。
 *
 * 上游以 API 34 为最低版本，直接调用高版本接口会在低版本抛 [NoSuchMethodError]。
 * 这里把降级判定集中到一处，避免各调用点重复写版本判断。
 */
object PlatformCompat {

    /** 公共目录的宿主路径；Android 10 旧版存储模式下普通进程可直接读写。 */
    const val PUBLIC_STORAGE_ROOT = "/storage/emulated/0"

    /** Android 10 及以下承载公共目录读写能力的运行时权限。 */
    val LEGACY_STORAGE_PERMISSIONS = arrayOf(
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.WRITE_EXTERNAL_STORAGE,
    )

    /**
     * 是否持有"所有文件访问"能力，即普通应用进程能否直接读写公共目录。
     *
     * API 30 起由 [Environment.isExternalStorageManager] 判定；API 29 没有该接口，
     * 等价能力来自 `READ/WRITE_EXTERNAL_STORAGE` 运行时授权加旧版存储模式，
     * 缺任一项时系统仍按隔离存储处理，公共目录实际不可访问。
     */
    fun hasAllFilesAccess(context: Context): Boolean =
        publicStorageAccess(context) == PublicStorageAccess.GRANTED

    /**
     * 运行时权限已授予、但旧版存储模式未生效，公共目录仍被系统隔离。
     * 此时应说明具体原因，而不是循环拉起授权。
     */
    internal fun publicStorageRestricted(context: Context): Boolean =
        publicStorageAccess(context) == PublicStorageAccess.RESTRICTED

    /**
     * 公共目录授权状态与下一步动作，权限健康页、工作区与共享目录三个入口共用。
     *
     * [canRequestAgain] 表示系统是否仍会弹出运行时授权框，仅在 API 29 判定未授权时使用。
     */
    internal fun publicStorageAccess(
        context: Context,
        canRequestAgain: Boolean = false,
    ): PublicStorageAccess {
        // 版本分流只做一次：API 30 起不查旧版运行时权限，API 29 也不去问只有 30 起才有的接口。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return resolvePublicStorageAccess(
                sdkInt = Build.VERSION.SDK_INT,
                runtimeGranted = false,
                legacyStorageActive = true,
                publicStorageReadable = true,
                allFilesManager = allFilesManager(),
                canRequestAgain = canRequestAgain,
            )
        }
        val runtimeGranted = LEGACY_STORAGE_PERMISSIONS.all { permission ->
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        }
        // 没给权限时结论已经确定，不再探测旧版存储模式与目录可读写性，省掉一次页面上的磁盘判断。
        return resolvePublicStorageAccess(
            sdkInt = Build.VERSION.SDK_INT,
            runtimeGranted = runtimeGranted,
            legacyStorageActive = !runtimeGranted || legacyStorageActive(),
            publicStorageReadable = !runtimeGranted || publicStorageReadable(),
            allFilesManager = false,
            canRequestAgain = canRequestAgain,
            publicStorageWritable = !runtimeGranted || publicStorageWritable(),
        )
    }

    /** Android 10 起才有旧版存储模式开关；更低版本按旧模型处理。 */
    private fun legacyStorageActive(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Environment.isExternalStorageLegacy()
        } else {
            true
        }

    /** 公共目录当前是否真的可读；隔离存储下该路径返回不可读。 */
    private fun publicStorageReadable(): Boolean = runCatching { File(PUBLIC_STORAGE_ROOT).canRead() }
        .getOrDefault(false)

    /** 公共目录当前是否真的可写；仅有读权限时仍不能当作可分享目录挂载。 */
    private fun publicStorageWritable(): Boolean = runCatching { File(PUBLIC_STORAGE_ROOT).canWrite() }
        .getOrDefault(false)

    /** API 30 起存在"所有文件访问"特殊授权，更低版本没有该接口。 */
    private fun allFilesManager(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            false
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