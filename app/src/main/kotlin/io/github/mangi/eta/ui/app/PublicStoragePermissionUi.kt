package io.github.mangi.eta.ui.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.PlatformCompat
import io.github.mangi.eta.core.PublicStorageAccess

/** 记录是否已经拉起过 Android 10 的运行时授权框，用于区分"还能再问"与"只能去应用详情"。 */
private const val PUBLIC_STORAGE_REQUESTED_KEY = "public_storage_permission_requested"

/**
 * 公共目录授权的统一入口：权限健康页、工作区与共享目录共用同一套版本分流与结果刷新。
 *
 * Android 11 起打开系统"所有文件访问"设置页，返回后按实际状态刷新；Android 10 拉起运行时读写权限，
 * 首次拒绝仍可重试，系统不再弹窗时引导到应用详情。授权成功后继续执行调用方挂起的操作（如打开目录选择），
 * 取消或拒绝则清除该操作，不会留下半成品挂载。
 *
 * 返回的 lambda 传入"授权成功后要继续做的事"，并发点击只受理第一次请求。
 */
@Composable
internal fun rememberPublicStorageAccessRequest(
    onSettled: (PublicStorageAccess) -> Unit,
): (onGranted: () -> Unit) -> Unit {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    var pendingOnGranted by remember { mutableStateOf<(() -> Unit)?>(null) }
    var requestInFlight by remember { mutableStateOf(false) }

    fun markRequested(requested: Boolean) {
        val preferences = Prefs.localAgentPreferences() ?: return
        runCatching { preferences.edit().putBoolean(PUBLIC_STORAGE_REQUESTED_KEY, requested).commit() }
    }

    fun canRequestAgain(): Boolean =
        activity?.shouldShowRequestPermissionRationale(Manifest.permission.WRITE_EXTERNAL_STORAGE) == true ||
            Prefs.localAgentPreferences()?.getBoolean(PUBLIC_STORAGE_REQUESTED_KEY, false) != true

    fun settle() {
        requestInFlight = false
        val access = PlatformCompat.publicStorageAccess(context, canRequestAgain())
        val pending = pendingOnGranted
        pendingOnGranted = null
        // 授权生效后重置"已申请过"，用户之后在系统设置里撤销仍可再次申请。
        if (access == PublicStorageAccess.GRANTED) markRequested(false)
        onSettled(access)
        when (access) {
            PublicStorageAccess.GRANTED -> pending?.invoke()
            PublicStorageAccess.APP_DETAILS -> openAppDetailsSettings(context)
            else -> Unit
        }
    }

    val runtimeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { settle() }
    val settingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { settle() }

    return { onGranted ->
        if (!requestInFlight) {
            when (val access = PlatformCompat.publicStorageAccess(context, canRequestAgain())) {
                PublicStorageAccess.GRANTED -> {
                    pendingOnGranted = null
                    onSettled(access)
                    onGranted()
                }
                PublicStorageAccess.RUNTIME_REQUEST -> {
                    pendingOnGranted = onGranted
                    requestInFlight = true
                    markRequested(true)
                    runtimeLauncher.launch(PlatformCompat.LEGACY_STORAGE_PERMISSIONS)
                }
                PublicStorageAccess.ALL_FILES_SETTINGS -> {
                    pendingOnGranted = onGranted
                    requestInFlight = true
                    if (!openAllFilesAccessSettings(context)) {
                        requestInFlight = false
                        pendingOnGranted = null
                        onSettled(PublicStorageAccess.APP_DETAILS)
                        openAppDetailsSettings(context)
                    }
                }
                PublicStorageAccess.APP_DETAILS -> {
                    pendingOnGranted = null
                    onSettled(access)
                    openAppDetailsSettings(context)
                }
                // 已给权限但旧版存储模式未生效：说明原因即可，反复申请不会改变结果。
                PublicStorageAccess.RESTRICTED -> {
                    pendingOnGranted = null
                    onSettled(access)
                }
            }
        }
    }
}

/** Android 11 起的系统"所有文件访问"设置页；个别系统没有页面时退回应用详情。 */
private fun openAllFilesAccessSettings(context: Context): Boolean =
    startActivityIfAvailable(
        context,
        Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        ),
    ) || startActivityIfAvailable(context, Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
