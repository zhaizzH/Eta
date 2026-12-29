package io.github.mangi.eta.ui.app

import android.Manifest
import android.content.ActivityNotFoundException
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

/** 系统授权页面入口，按顺序回退：任一入口在系统上不存在时继续尝试下一个。 */
internal enum class PublicStorageSettingsTarget {
    APP_ALL_FILES,
    ALL_FILES,
    APP_DETAILS,
}

internal fun publicStorageSettingsTargets(access: PublicStorageAccess): List<PublicStorageSettingsTarget> =
    when (access) {
        PublicStorageAccess.ALL_FILES_SETTINGS -> listOf(
            PublicStorageSettingsTarget.APP_ALL_FILES,
            PublicStorageSettingsTarget.ALL_FILES,
            PublicStorageSettingsTarget.APP_DETAILS,
        )
        PublicStorageAccess.APP_DETAILS -> listOf(PublicStorageSettingsTarget.APP_DETAILS)
        else -> emptyList()
    }

/**
 * 逐个入口尝试打开系统页面。缺少处理 Activity、没有可用的 Activity 上下文或启动器尚未就绪时
 * 继续回退；全部失败返回 null，由调用方清理进行中的请求。
 */
internal fun <T> launchWithFallback(targets: List<T>, attempt: (T) -> Unit): T? {
    for (target in targets) {
        try {
            attempt(target)
            return target
        } catch (_: ActivityNotFoundException) {
            // 当前入口在系统上不存在，继续尝试下一个。
        } catch (_: SecurityException) {
            // 系统限制了该入口，继续尝试下一个。
        } catch (_: IllegalStateException) {
            // 缺少可用的 Activity 上下文或启动器未就绪，继续尝试下一个。
        }
    }
    return null
}

private fun settingsIntent(context: Context, target: PublicStorageSettingsTarget): Intent =
    when (target) {
        PublicStorageSettingsTarget.APP_ALL_FILES -> Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.fromParts("package", context.packageName, null),
        )
        PublicStorageSettingsTarget.ALL_FILES -> Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        PublicStorageSettingsTarget.APP_DETAILS -> Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        )
    }

/**
 * 公共目录授权的统一入口：权限健康页、工作区与共享目录共用同一套版本分流与结果刷新。
 *
 * Android 11 起打开系统"所有文件访问"设置页，返回后按实际状态刷新；Android 10 拉起运行时读写权限，
 * 首次拒绝仍可重试，系统不再弹窗时由用户再次点击引导到应用详情。授权成功后继续执行调用方挂起的操作
 * （如打开目录选择），取消或拒绝则清除该操作，不会留下半成品挂载。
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

    fun currentAccess(): PublicStorageAccess = PlatformCompat.publicStorageAccess(context, canRequestAgain())

    // 系统页面返回后只重新判定一次：未授权时清除待继续操作并等用户再次点击，
    // 不在返回时自动重开详情页，避免拒绝后陷入反复跳转。
    fun settleOnReturn() {
        requestInFlight = false
        val pending = pendingOnGranted
        pendingOnGranted = null
        val access = currentAccess()
        if (access == PublicStorageAccess.GRANTED) markRequested(false)
        onSettled(access)
        if (access == PublicStorageAccess.GRANTED) pending?.invoke()
    }

    fun failLaunch() {
        requestInFlight = false
        pendingOnGranted = null
        onSettled(currentAccess())
    }

    val runtimeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { settleOnReturn() }
    val settingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { settleOnReturn() }

    fun launchSettings(targets: List<PublicStorageSettingsTarget>) {
        val launched = launchWithFallback(targets) { target ->
            settingsLauncher.launch(settingsIntent(context, target))
        }
        if (launched == null) failLaunch()
    }

    return { onGranted ->
        if (!requestInFlight) {
            when (val access = currentAccess()) {
                PublicStorageAccess.GRANTED -> {
                    pendingOnGranted = null
                    onSettled(access)
                    onGranted()
                }
                PublicStorageAccess.RUNTIME_REQUEST -> {
                    pendingOnGranted = onGranted
                    requestInFlight = true
                    markRequested(true)
                    val launched = try {
                        runtimeLauncher.launch(PlatformCompat.LEGACY_STORAGE_PERMISSIONS)
                        true
                    } catch (_: IllegalStateException) {
                        false
                    } catch (_: SecurityException) {
                        false
                    }
                    if (!launched) {
                        markRequested(false)
                        failLaunch()
                    }
                }
                PublicStorageAccess.ALL_FILES_SETTINGS, PublicStorageAccess.APP_DETAILS -> {
                    pendingOnGranted = onGranted
                    requestInFlight = true
                    launchSettings(publicStorageSettingsTargets(access))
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
