package io.github.mangi.eta.core

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment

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
}
