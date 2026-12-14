package io.github.mangi.eta.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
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
}
