package io.github.mangi.eta.hook.support

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method
import io.github.mangi.eta.core.ModuleConfig
import io.github.mangi.eta.core.ModuleLogger
import io.github.mangi.eta.core.safeLogType

internal object HookSupport {

    @Volatile
    private var cachedSystemContext: Context? = null

    /**
     * 查找 `SystemServer.startOtherServices`。
     *
     * Android 12 起该方法接收 `TimingsTraceAndSlog`；更早的版本（含 Android 10）为无参方法，
     * 且系统框架里没有该类型，必须回退到无参签名，否则整条系统级钩子都会被判定为缺失。
     */
    fun findStartOtherServices(
        classLoader: ClassLoader,
        systemServerClass: Class<*>,
    ): Method? {
        val timingsClass = findClassOrNull(classLoader, ModuleConfig.TIMINGS_TRACE_AND_SLOG_CLASS)
        if (timingsClass != null) {
            findMethod(systemServerClass, "startOtherServices", timingsClass)?.let { return it }
        }
        return findMethod(systemServerClass, "startOtherServices")
    }

    fun findClassOrNull(classLoader: ClassLoader, className: String): Class<*>? =
        try {
            Class.forName(className, false, classLoader)
        } catch (_: ClassNotFoundException) {
            null
        } catch (_: LinkageError) {
            null
        }

    fun findMethod(
        clazz: Class<*>,
        name: String,
        vararg parameterTypes: Class<*>
    ): Method? {
        var current: Class<*>? = clazz
        while (current != null) {
            try {
                return current.getDeclaredMethod(name, *parameterTypes).apply { isAccessible = true }
            } catch (_: NoSuchMethodException) {
                // 继续检查父类。
            } catch (_: SecurityException) {
                // 当前类受限时，父类仍可能公开兼容入口。
            } catch (_: LinkageError) {
                // ROM 类签名引用缺失类型时按目标不存在处理，不能击穿 system_server。
            }
            current = current.superclass
        }
        return null
    }

    /**
     * 安装期按结构筛选公开方法。ROM 签名引用缺失类型时按目标不存在处理。
     */
    fun findPublicMethod(
        clazz: Class<*>,
        predicate: (Method) -> Boolean
    ): Method? = try {
        clazz.methods.firstOrNull(predicate)
    } catch (_: SecurityException) {
        null
    } catch (_: LinkageError) {
        null
    }

    /**
     * 安装期按结构筛选声明方法。单个方法不可访问时跳过，不影响其他候选项。
     */
    fun findDeclaredMethods(
        clazz: Class<*>,
        makeAccessible: Boolean = false,
        predicate: (Method) -> Boolean
    ): List<Method> = try {
        clazz.declaredMethods
            .filter(predicate)
            .filter { method ->
                !makeAccessible || try {
                    method.isAccessible = true
                    true
                } catch (_: SecurityException) {
                    false
                } catch (_: LinkageError) {
                    false
                }
            }
    } catch (_: SecurityException) {
        emptyList()
    } catch (_: LinkageError) {
        emptyList()
    }

    fun findField(clazz: Class<*>, name: String): Field? {
        var current: Class<*>? = clazz
        while (current != null) {
            try {
                return current.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: NoSuchFieldException) {
                // 继续检查父类。
            } catch (_: SecurityException) {
                // 当前类受限时，父类仍可能公开兼容字段。
            } catch (_: LinkageError) {
                // ROM 类签名引用缺失类型时按目标不存在处理，不能击穿 system_server。
            }
            current = current.superclass
        }
        return null
    }

    /**
     * 把类里名字含 [namePart] 的声明方法渲染成 `名称(参数简单名):返回类型` 列表。
     *
     * 厂商 SystemUI 可能换名或混淆助理分派点，安装失败时把这串签名写进 `hooks.missing`，
     * 才能在 logcat 里直接看出是“类没找到”还是“方法签名变了”。
     */
    fun describeMethods(
        clazz: Class<*>,
        namePart: String,
        limit: Int = 6,
    ): String {
        val methods = try {
            clazz.declaredMethods.filter { it.name.contains(namePart, ignoreCase = true) }
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: LinkageError) {
            emptyList()
        }
        if (methods.isEmpty()) {
            return "${clazz.name} 没有名字含 \"$namePart\" 的声明方法"
        }
        val rendered = methods.take(limit).joinToString("; ") { method ->
            "${method.name}(${method.parameterTypes.joinToString(",") { it.simpleName }}):" +
                method.returnType.simpleName
        }
        val truncated = if (methods.size > limit) " …共 ${methods.size} 个" else ""
        return "$rendered$truncated"
    }

    /**
     * 进程内拿不到任何组件的 `mContext` 时，取系统上下文启动入口。
     *
     * SystemUI 与 system_server 都以系统身份运行，用系统上下文 `startActivity` 与用组件
     * 自身字段里的 Context 等价；不在热路径重复解析，成功一次后缓存。
     */
    fun systemContextOrNull(): Context? {
        cachedSystemContext?.let { return it }
        return runCatching {
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            val currentThread = activityThreadClass
                .getDeclaredMethod("currentActivityThread")
                .invoke(null)
                ?: return@runCatching null
            activityThreadClass.getDeclaredMethod("getSystemContext").invoke(currentThread) as? Context
        }.getOrNull()?.also { cachedSystemContext = it }
    }

    fun getFieldValue(target: Any, name: String): Any? {
        val field = findField(target.javaClass, name) ?: return null
        return try {
            field.get(target)
        } catch (_: IllegalAccessException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun invokeNoArgs(target: Any, name: String): Any? {
        val method = findMethod(target.javaClass, name) ?: return null
        return try {
            method.invoke(target)
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun deoptimize(
        module: XposedModule,
        logger: ModuleLogger,
        executable: Executable,
        description: String
    ) {
        try {
            val deoptimized = module.deoptimize(executable)
            logger.debug { "Deopt $description = $deoptimized" }
        } catch (exception: Exception) {
            logger.warn("Deopt 失败: $description, type=${exception.safeLogType()}")
        }
    }

    fun extractPackageName(componentOrPackage: String?): String? {
        if (componentOrPackage.isNullOrBlank()) return null
        return ComponentName.unflattenFromString(componentOrPackage)?.packageName
            ?: componentOrPackage.substringBefore('/', componentOrPackage)
    }

    fun isPackageInstalled(context: Context, packageName: String): Boolean = try {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    fun resolvesActivity(context: Context, intent: Intent): Boolean =
        context.packageManager.resolveActivity(intent, 0) != null
}
