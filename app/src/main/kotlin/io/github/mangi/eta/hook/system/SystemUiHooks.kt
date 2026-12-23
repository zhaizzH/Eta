package io.github.mangi.eta.hook.system

import io.github.mangi.eta.hook.support.HookSupport
import io.github.mangi.eta.hook.support.HookInstallation
import io.github.mangi.eta.hook.support.HookRegistrar
import io.github.mangi.eta.core.ModuleConfig
import io.github.mangi.eta.core.ModuleLogger

import android.content.Context
import android.os.Bundle
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.config.PowerAssistantTarget
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object SystemUiHooks {
    private const val OCR_LONG_PRESS_HAPTIC_EFFECT_ID = 1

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
