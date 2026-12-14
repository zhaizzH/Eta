package io.github.mangi.eta.agent.overlay

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.os.Build

/**
 * Agent 前台操作的触感语义。
 *
 * 优先让系统根据线性马达能力渲染预定义 primitive；设备不支持时退回系统 effect，
 * 避免固定时长、默认振幅带来的持续嗡鸣感。
 */
internal object AgentHapticFeedback {
    enum class Type(
        val primitiveId: Int,
        val primitiveScale: Float,
        val fallbackEffectId: Int,
    ) {
        TAP(
            primitiveId = VibrationEffect.Composition.PRIMITIVE_CLICK,
            primitiveScale = 0.45f,
            fallbackEffectId = VibrationEffect.EFFECT_TICK,
        ),
        LONG_PRESS(
            primitiveId = VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
            primitiveScale = 0.7f,
            fallbackEffectId = VibrationEffect.EFFECT_HEAVY_CLICK,
        ),
        SWIPE(
            primitiveId = VibrationEffect.Composition.PRIMITIVE_TICK,
            primitiveScale = 0.32f,
            fallbackEffectId = VibrationEffect.EFFECT_TICK,
        ),
        RUN_STARTED(
            primitiveId = VibrationEffect.Composition.PRIMITIVE_CLICK,
            primitiveScale = 0.62f,
            fallbackEffectId = VibrationEffect.EFFECT_CLICK,
        ),
    }

    fun perform(context: Context, type: Type) {
        if (!isSystemHapticEnabled(context)) return
        val vibrator = resolveVibrator(context) ?: return
        if (!vibrator.hasVibrator()) return

        // 振动原语与组合振动自 API 30 才提供，低版本退回预定义效果。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            runCatching { vibrator.vibrate(VibrationEffect.createPredefined(type.fallbackEffectId)) }
            return
        }
        runCatching {
            val supportsPrimitive = vibrator
                .arePrimitivesSupported(type.primitiveId)
                .firstOrNull() == true
            val effect = if (supportsPrimitive) {
                VibrationEffect.startComposition()
                    .addPrimitive(type.primitiveId, type.primitiveScale)
                    .compose()
            } else {
                VibrationEffect.createPredefined(type.fallbackEffectId)
            }
            vibrator.vibrate(effect)
        }
    }

    /** VibratorManager 自 API 31 才存在，低版本直接取 Vibrator 服务。 */
    private fun resolveVibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    @Suppress("DEPRECATION")
    private fun isSystemHapticEnabled(context: Context): Boolean =
        runCatching {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.HAPTIC_FEEDBACK_ENABLED,
                1,
            ) != 0
        }.getOrDefault(true)
}