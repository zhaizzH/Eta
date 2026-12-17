package io.github.mangi.eta.hook.system

import android.os.Bundle
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal data class ShowSessionHookTarget(
    val hostClass: Class<*>,
    val method: Method,
) {
    val parameterCount: Int get() = method.parameterTypes.size
}

/**
 * 定位 `showSessionForActiveService` 的真实宿主类。
 *
 * Android 10 起该方法声明在 `VoiceInteractionManagerService` 的内部 Stub 类上，而不是外层
 * `SystemService`；高版本的内部类名会变，所以按“声明方法”扫描外层类与它的直接内部类，
 * 不依赖具体类名。方法本身仍用完整签名匹配：`(Bundle, int, …)`。
 */
internal fun findShowSessionForActiveService(serviceClass: Class<*>): ShowSessionHookTarget? {
    val hosts = buildList {
        add(serviceClass)
        addAll(
            try {
                serviceClass.declaredClasses.toList()
            } catch (_: SecurityException) {
                emptyList()
            } catch (_: LinkageError) {
                emptyList()
            },
        )
    }
    return hosts.firstNotNullOfOrNull { host ->
        selectShowSessionMethod(host)?.let { ShowSessionHookTarget(host, it) }
    }
}

/**
 * Android 10 的 AIDL 是 `(Bundle, int, IVoiceInteractionSessionShowCallback, IBinder)`，
 * 高版本追加了 `IVoiceInteractionSession`。两者都只读取返回值，优先接本机基线签名。
 */
private fun selectShowSessionMethod(host: Class<*>): Method? {
    val candidates = try {
        host.declaredMethods.filter { method ->
            method.name == "showSessionForActiveService" &&
                // 抽象声明没有函数体，挂上去不会触发。
                !Modifier.isAbstract(method.modifiers) &&
                method.parameterTypes.size >= 2 &&
                method.parameterTypes[0] == Bundle::class.java &&
                method.parameterTypes[1] == Int::class.javaPrimitiveType
        }
    } catch (_: SecurityException) {
        return null
    } catch (_: LinkageError) {
        return null
    }
    if (candidates.isEmpty()) return null

    val method = candidates.firstOrNull { it.parameterTypes.size == ANDROID_10_PARAMETER_COUNT }
        ?: candidates.firstOrNull { it.parameterTypes.size == WITH_SESSION_PARAMETER_COUNT }
        ?: candidates.first()
    return try {
        method.isAccessible = true
        method
    } catch (_: SecurityException) {
        method
    } catch (_: LinkageError) {
        method
    }
}

private const val ANDROID_10_PARAMETER_COUNT = 4
private const val WITH_SESSION_PARAMETER_COUNT = 5
