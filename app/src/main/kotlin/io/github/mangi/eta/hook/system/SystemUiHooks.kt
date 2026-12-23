package io.github.mangi.eta.hook.system

import io.github.mangi.eta.hook.support.HookSupport
import io.github.mangi.eta.hook.support.HookInstallation
import io.github.mangi.eta.hook.support.HookRegistrar
import io.github.mangi.eta.core.ModuleConfig
import io.github.mangi.eta.core.ModuleLogger

import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.config.PowerAssistantTarget
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

internal object SystemUiHooks {
    private const val OCR_LONG_PRESS_HAPTIC_EFFECT_ID = 1
    private const val CORNER_PATH_RENDERER_CLASS =
        "com.android.systemui.assist.ui.CircularCornerPathRenderer"
    private const val CORNER_ENUM_CLASS =
        "com.android.systemui.assist.ui.CornerPathRenderer${'$'}Corner"
    private const val CORNER_PATH_EXPONENT = 3.2f
    // 与 EtaAssistantEdgeGlow 保持同一套实测比例：一加 7 Pro 顶部 rx≈0.95R、ry≈0.91R，
    // 底部 rx≈1.0R、ry≈0.91R，曲线为指数约 3.2 的 superellipse。
    private const val CORNER_PATH_TOP_RX_SCALE = 0.95f
    private const val CORNER_PATH_BOTTOM_RX_SCALE = 1.0f
    private const val CORNER_PATH_RY_SCALE = 0.91f
    private const val CORNER_PATH_STEPS = 24
    private const val HALF_PI = (Math.PI / 2.0).toFloat()

    @Volatile
    private var systemUiClassLoader: ClassLoader? = null

    @Volatile
    private var vibrationHelperGetInstanceMethod: Method? = null

    @Volatile
    private var vibrationHelperVibrateCustomizedMethod: Method? = null

    fun install(
        module: XposedModule,
        rootLogger: ModuleLogger,
        classLoader: ClassLoader
    ): HookInstallation {
        val hooks = HookRegistrar(module, rootLogger, "SystemUI")
        val logger = hooks.logger
        return hooks.install {
            systemUiClassLoader = classLoader
            hookOcrLongPress(hooks, classLoader, logger)
            hookAssistManager(hooks, classLoader)
            hookCommandQueue(hooks, classLoader)
            hookOemAssistantDispatch(hooks, classLoader)
            hookInvocationLightsCornerPath(hooks, classLoader)
        }
    }

    /**
     * 手势唤醒的助理分派在 SystemUI 的 AssistManager。
     *
     * 目标为 Eta 时不再交给系统决定：系统在拿不到助理会话时会回落到厂商自带助手，
     * 这里直接启动 Eta 的 ACTION_ASSIST 入口，会话可用时由该入口自行建立会话，
     * 进程被回收时也能冷启动浮窗。
     */
    private fun hookAssistManager(
        hooks: HookRegistrar,
        classLoader: ClassLoader,
    ) {
        val assistManagerClass = HookSupport.findClassOrNull(classLoader, ModuleConfig.ASSIST_MANAGER_CLASS)
        if (assistManagerClass == null) {
            hooks.missing(
                id = "systemui.assist-dispatch",
                description = "AssistManager.startAssist",
                detail = "未找到类 ${ModuleConfig.ASSIST_MANAGER_CLASS}（厂商 SystemUI 可能换名或混淆）",
            )
            return
        }
        val startAssistMethod = HookSupport.findMethod(assistManagerClass, "startAssist", Bundle::class.java)
        if (startAssistMethod == null) {
            hooks.missing(
                id = "systemui.assist-dispatch",
                description = "AssistManager.startAssist",
                detail = "未找到 startAssist(Bundle)；" +
                    HookSupport.describeMethods(assistManagerClass, "assist"),
            )
            return
        }

        hookAssistDispatch(
            hooks = hooks,
            method = startAssistMethod,
            id = "systemui.assist-dispatch",
            description = "AssistManager.startAssist",
        )
    }

    /**
     * AOSP 的 `StatusBarManagerService.startAssist` → `IStatusBar.startAssist` 落在
     * `CommandQueue.startAssist(Bundle)`，它再转给 AssistManager。
     *
     * 厂商 SystemUI 可能只保留其中一层，两层分别接；命中任一层都会吞掉原派发。
     */
    private fun hookCommandQueue(
        hooks: HookRegistrar,
        classLoader: ClassLoader,
    ) {
        val commandQueueClass = HookSupport.findClassOrNull(classLoader, ModuleConfig.COMMAND_QUEUE_CLASS)
        if (commandQueueClass == null) {
            hooks.missing(
                id = "systemui.command-queue-assist",
                description = "CommandQueue.startAssist",
                detail = "未找到类 ${ModuleConfig.COMMAND_QUEUE_CLASS}",
            )
            return
        }
        val startAssistMethod = HookSupport.findMethod(commandQueueClass, "startAssist", Bundle::class.java)
        if (startAssistMethod == null) {
            hooks.missing(
                id = "systemui.command-queue-assist",
                description = "CommandQueue.startAssist",
                detail = "未找到 startAssist(Bundle)；" +
                    HookSupport.describeMethods(commandQueueClass, "assist"),
            )
            return
        }

        hookAssistDispatch(
            hooks = hooks,
            method = startAssistMethod,
            id = "systemui.command-queue-assist",
            description = "CommandQueue.startAssist",
        )
    }

    /**
     * 厂商版 `AssistManager` 里有两条与默认助理设置无关的硬编码分支，真机（氢OS 10 /
     * ColorOS 7 的 `OPSystemUI`）实测存在：
     *
     * - `launchHeyTapVoiceAssist()` 直接 `startService` 小布的
     *   `com.heytap.speechassist/.core.SpeechService`。`startAssist(Bundle)` 只要发现派发
     *   Bundle 带 `com.heytap.speechassist=true` 就走这条分支而不是 `startAssistInternal`，
     *   于是 Eta 入口与被吞掉的原派发之间只要有任何一条路径落到这里，小布就会被拉起来。
     * - `startAssistActivity()` 在 `assist_structure_enabled` 打开时无条件 `showDisclosure()`，
     *   弹出系统隐私声明横幅；这条横幅不属于 Eta 的唤醒流程，会盖在 Eta 浮窗上。
     *
     * 目标为 Eta 时前者改判为拉起 Eta 入口并吞掉，后者直接跳过；其余目标一律走原逻辑。
     */
    private fun hookOemAssistantDispatch(
        hooks: HookRegistrar,
        classLoader: ClassLoader,
    ) {
        val assistManagerClass = HookSupport.findClassOrNull(classLoader, ModuleConfig.ASSIST_MANAGER_CLASS)
        if (assistManagerClass == null) {
            hooks.skipped(
                id = "systemui.oem-voice-assist",
                description = "AssistManager.launchHeyTapVoiceAssist",
                detail = "未找到类 ${ModuleConfig.ASSIST_MANAGER_CLASS}，跳过厂商助手硬编码分支拦截",
            )
            return
        }
        val logger = hooks.logger

        val heyTapLaunchMethod = HookSupport.findMethod(assistManagerClass, "launchHeyTapVoiceAssist")
        if (heyTapLaunchMethod == null) {
            hooks.skipped(
                id = "systemui.oem-voice-assist",
                description = "AssistManager.launchHeyTapVoiceAssist",
                detail = "AssistManager 没有 launchHeyTapVoiceAssist()，跳过厂商助手硬编码分支拦截",
            )
        } else {
            hooks.intercept(
                id = "systemui.oem-voice-assist",
                executable = heyTapLaunchMethod,
                description = "AssistManager.launchHeyTapVoiceAssist",
            ) { chain ->
                val target = Prefs.powerAssistantTarget()
                if (target != PowerAssistantTarget.ETA) {
                    return@intercept chain.proceed()
                }
                val context = resolveContext(chain.getThisObject())
                if (context == null) {
                    logger.warnThrottled("systemui_heytap_context") {
                        "SystemUI: launchHeyTapVoiceAssist 缺少 Context，回退原逻辑"
                    }
                    return@intercept chain.proceed()
                }
                if (EtaAssistLaunch.launch(context, target, logger, "SystemUI launchHeyTapVoiceAssist")) {
                    null
                } else {
                    chain.proceed()
                }
            }
        }

        val showDisclosureMethod = HookSupport.findMethod(assistManagerClass, "showDisclosure")
        if (showDisclosureMethod == null) {
            hooks.skipped(
                id = "systemui.assist-disclosure",
                description = "AssistManager.showDisclosure",
                detail = "AssistManager 没有 showDisclosure()，跳过系统隐私声明拦截",
            )
        } else {
            hooks.intercept(
                id = "systemui.assist-disclosure",
                executable = showDisclosureMethod,
                description = "AssistManager.showDisclosure",
            ) { chain ->
                // 目标为 Eta 时唤醒反馈由 Eta 入口与浮窗负责，系统隐私声明横幅只会盖在 Eta 界面上。
                if (Prefs.powerAssistantTarget() == PowerAssistantTarget.ETA) {
                    null
                } else {
                    chain.proceed()
                }
            }
        }
    }

    /**
     * 两条链路共用同一套接管逻辑：目标为 Eta 时启动入口并吞掉原派发，其余情况一律走原逻辑。
     * 入口启动失败时同样交还原派发，异常由 HookRegistrar 的 PROTECTIVE 语义回退原方法。
     */
    private fun hookAssistDispatch(
        hooks: HookRegistrar,
        method: Method,
        id: String,
        description: String,
    ) {
        // 接口/抽象声明上没有函数体，挂上去不会触发，按缺失记录而不是伪造 INSTALLED。
        if (Modifier.isAbstract(method.modifiers)) {
            hooks.missing(
                id = id,
                description = description,
                detail = "$description 是抽象方法，真实实现不在该声明上",
            )
            return
        }
        val logger = hooks.logger
        hooks.intercept(
            id = id,
            executable = method,
            description = description,
        ) { chain ->
            val target = Prefs.powerAssistantTarget()
            if (target != PowerAssistantTarget.ETA) {
                return@intercept chain.proceed()
            }
            val context = resolveContext(chain.getThisObject())
            if (context == null) {
                logger.warnThrottled("systemui_assist_context") {
                    "SystemUI: $description 缺少 Context，回退原派发"
                }
                return@intercept chain.proceed()
            }
            if (EtaAssistLaunch.launch(context, target, logger, "SystemUI $description")) {
                null
            } else {
                chain.proceed()
            }
        }
    }

    /**
     * 系统白色助手边缘光（InvocationLightsView）通过 CircularCornerPathRenderer 绘制四角，
     * 它用系统 rounded_corner_radius_top/bottom 做正圆弧近似；一加 7 Pro 实际面板是连续圆角
     * superellipse，白光会在拐角处明显压到屏幕外。这里替换 getCornerPath 的返回值，让系统
     * 白光与 EtaAssistantEdgeGlow 使用同一套连续圆角曲线；其他 OEM 或方法缺失时走原逻辑。
     */
    private fun hookInvocationLightsCornerPath(
        hooks: HookRegistrar,
        classLoader: ClassLoader,
    ) {
        val id = "systemui.assist-edge-light-corners"
        val description = "CircularCornerPathRenderer.getCornerPath"
        if (!isContinuousCornerOem()) return
        val rendererClass = HookSupport.findClassOrNull(classLoader, CORNER_PATH_RENDERER_CLASS)
        if (rendererClass == null) {
            hooks.skipped(
                id = id,
                description = description,
                detail = "未找到类 $CORNER_PATH_RENDERER_CLASS，跳过助手边缘光圆角适配",
            )
            return
        }
        val cornerClass = HookSupport.findClassOrNull(classLoader, CORNER_ENUM_CLASS)
        if (cornerClass == null) {
            hooks.skipped(
                id = id,
                description = description,
                detail = "未找到枚举 $CORNER_ENUM_CLASS，跳过助手边缘光圆角适配",
            )
            return
        }
        val getCornerPath = HookSupport.findMethod(rendererClass, "getCornerPath", cornerClass)
        val widthField = HookSupport.findField(rendererClass, "mWidth")
        val heightField = HookSupport.findField(rendererClass, "mHeight")
        val topRadiusField = HookSupport.findField(rendererClass, "mCornerRadiusTop")
        val bottomRadiusField = HookSupport.findField(rendererClass, "mCornerRadiusBottom")
        if (getCornerPath == null || widthField == null || heightField == null ||
            topRadiusField == null || bottomRadiusField == null
        ) {
            hooks.skipped(
                id = id,
                description = description,
                detail = "CircularCornerPathRenderer 字段或方法缺失，跳过助手边缘光圆角适配",
            )
            return
        }
        val cacheLock = Any()
        var cachedGeometry: IntArray? = null
        var cachedPaths: Map<String, Path> = emptyMap()
        hooks.intercept(
            id = id,
            executable = getCornerPath,
            description = description,
        ) { chain ->
            val renderer = chain.getThisObject() ?: return@intercept chain.proceed()
            val cornerName = (chain.getArg(0) as? Enum<*>)?.name ?: return@intercept chain.proceed()
            val geometry = runCatching {
                intArrayOf(
                    widthField.getInt(renderer),
                    heightField.getInt(renderer),
                    topRadiusField.getInt(renderer),
                    bottomRadiusField.getInt(renderer),
                )
            }.getOrNull() ?: return@intercept chain.proceed()
            val path = synchronized(cacheLock) {
                val previous = cachedGeometry
                if (previous == null || !previous.contentEquals(geometry)) {
                    cachedPaths = buildInvocationCornerPaths(
                        width = geometry[0],
                        height = geometry[1],
                        cornerRadiusTop = geometry[2],
                        cornerRadiusBottom = geometry[3],
                    )
                    cachedGeometry = geometry.copyOf()
                }
                cachedPaths[cornerName]
            } ?: return@intercept chain.proceed()
            path
        }
    }

    private fun buildInvocationCornerPaths(
        width: Int,
        height: Int,
        cornerRadiusTop: Int,
        cornerRadiusBottom: Int,
    ): Map<String, Path> {
        val w = width.toFloat()
        val h = height.toFloat()
        val topRx = cornerRadiusTop * CORNER_PATH_TOP_RX_SCALE
        val topRy = cornerRadiusTop * CORNER_PATH_RY_SCALE
        val bottomRx = cornerRadiusBottom * CORNER_PATH_BOTTOM_RX_SCALE
        val bottomRy = cornerRadiusBottom * CORNER_PATH_RY_SCALE
        return mapOf(
            "TOP_LEFT" to buildInvocationCornerPath(
                cx = topRx, cy = topRy, rx = topRx, ry = topRy,
                sx = -1f, sy = -1f, startT = HALF_PI, endT = 0f,
            ),
            "TOP_RIGHT" to buildInvocationCornerPath(
                cx = w - topRx, cy = topRy, rx = topRx, ry = topRy,
                sx = 1f, sy = -1f, startT = 0f, endT = HALF_PI,
            ),
            "BOTTOM_RIGHT" to buildInvocationCornerPath(
                cx = w - bottomRx, cy = h - bottomRy, rx = bottomRx, ry = bottomRy,
                sx = 1f, sy = 1f, startT = HALF_PI, endT = 0f,
            ),
            "BOTTOM_LEFT" to buildInvocationCornerPath(
                cx = bottomRx, cy = h - bottomRy, rx = bottomRx, ry = bottomRy,
                sx = -1f, sy = 1f, startT = 0f, endT = HALF_PI,
            ),
        )
    }

    private fun buildInvocationCornerPath(
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        sx: Float,
        sy: Float,
        startT: Float,
        endT: Float,
    ): Path {
        val path = Path()
        val power = 2.0 / CORNER_PATH_EXPONENT
        for (index in 0..CORNER_PATH_STEPS) {
            val t = startT + (endT - startT) * (index.toFloat() / CORNER_PATH_STEPS)
            val c = cos(t).coerceAtLeast(0f).toDouble().pow(power).toFloat()
            val s = sin(t).coerceAtLeast(0f).toDouble().pow(power).toFloat()
            val x = cx + sx * rx * c
            val y = cy + sy * ry * s
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        return path
    }

    private fun isContinuousCornerOem(): Boolean {
        val brand = "${Build.BRAND} ${Build.MANUFACTURER}".lowercase()
        return "oneplus" in brand || "oplus" in brand || "oppo" in brand || "realme" in brand
    }

    private fun hookOcrLongPress(
        hooks: HookRegistrar,
        classLoader: ClassLoader,
        logger: ModuleLogger,
    ) {
        val businessClass = HookSupport.findClassOrNull(classLoader, ModuleConfig.OCR_BUSINESS_CLASS)
        val onLongPressedMethod = businessClass?.let {
            HookSupport.findMethod(it, "onLongPressed")
        }
        if (onLongPressedMethod == null) {
            hooks.missing(
                id = "systemui.ocr-long-press",
                description = "OplusOcrScreenBusiness.onLongPressed",
                detail = "未找到 OplusOcrScreenBusiness.onLongPressed()"
            )
            return
        }

        hooks.intercept(
            id = "systemui.ocr-long-press",
            executable = onLongPressedMethod,
            description = "OplusOcrScreenBusiness.onLongPressed"
        ) { chain ->
            // 开关关闭则走原 OCR 逻辑。
            if (!Prefs.isEnabled(Prefs.Keys.GESTURE_BAR_CIRCLE_TO_SEARCH)) {
                return@intercept chain.proceed()
            }
            val context = resolveContext(chain.getThisObject())
            if (context == null) {
                logger.warnThrottled("systemui_context") {
                    "SystemUI 无法取得 Context，回退原 OCR 逻辑"
                }
                return@intercept chain.proceed()
            }

            if (!CircleToSearchInvoker.isAvailable(
                    context,
                    logger,
                    "SystemUI",
                    "回退原 OCR 逻辑"
                )
            ) {
                return@intercept chain.proceed()
            }

            if (CircleToSearchInvoker.trigger(logger, "SystemUI")) {
                performOriginalLongPressHaptic(context, logger)
                null
            } else {
                chain.proceed()
            }
        }
    }

    private fun resolveContext(target: Any): Context? =
        HookSupport.invokeNoArgs(target, "getContext") as? Context
            ?: HookSupport.getFieldValue(target, "context") as? Context
            ?: HookSupport.getFieldValue(target, "mContext") as? Context
            ?: HookSupport.getFieldValue(target, "mOcrContext") as? Context
            // SystemUI 组件的 Context 字段名随厂商改动，兜底用进程级系统上下文，避免因此放弃接管。
            ?: HookSupport.systemContextOrNull()

    private fun performOriginalLongPressHaptic(context: Context, logger: ModuleLogger) {
        val vibrationHelper = resolveVibrationHelper(context) ?: run {
            logger.warnThrottled("systemui_cts_vibration_helper_missing") {
                "SystemUI: 无法取得原生 VibrationHelper，跳过导航条长按震动"
            }
            return
        }

        if (!invokeVibrateCustomized(vibrationHelper, context)) {
            logger.warnThrottled("systemui_cts_linear_haptic_failed") {
                "SystemUI: 调用原生导航条长按震动失败"
            }
        }
    }

    private fun resolveVibrationHelper(context: Context): Any? {
        val classLoader = systemUiClassLoader ?: return null
        val helperClass = HookSupport.findClassOrNull(
            classLoader,
            "com.oplus.systemui.navigationbar.gesture.VibrationHelper"
        ) ?: return null
        val getInstance = vibrationHelperGetInstanceMethod
            ?: HookSupport.findMethod(helperClass, "getInstance", Context::class.java)
                ?.also { vibrationHelperGetInstanceMethod = it }
            ?: return null
        return runCatching { getInstance.invoke(null, context) }.getOrNull()
    }

    private fun invokeVibrateCustomized(vibrationHelper: Any, context: Context): Boolean {
        val method = vibrationHelperVibrateCustomizedMethod
            ?: HookSupport.findMethod(
                vibrationHelper.javaClass,
                "vibrateCustomized",
                Context::class.java,
                Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!
            )?.also { vibrationHelperVibrateCustomizedMethod = it }
            ?: return false
        return runCatching {
            method.invoke(vibrationHelper, context, OCR_LONG_PRESS_HAPTIC_EFFECT_ID, false)
            true
        }.getOrDefault(false)
    }
}
