package io.github.mangi.eta.hook.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import io.github.mangi.eta.config.PowerAssistantTarget
import io.github.mangi.eta.core.AgentLogger
import io.github.mangi.eta.core.ModuleConfig
import io.github.mangi.eta.core.safeLogType

/**
 * 手势到助理的最后一跳：直接拉起 Eta 的助理入口 Activity。
 *
 * 系统在拿不到助理会话时会把手势放行给厂商自带助手（这台机器是小布），因此命中目标为 Eta
 * 的派发点后必须由模块自己完成启动；入口 Activity 负责建立会话或退回浮窗，Eta 进程被回收
 * 时也能冷启动。
 */
internal object EtaAssistLaunch {
    // 同一次手势可能先后命中 SystemUI 与 system_server 两条派发链路，去重避免入口被拉起两次。
    private const val DISPATCH_DEDUP_MS = 1_000L
    private const val NO_DISPATCH = Long.MIN_VALUE / 2

    private val assistComponent = ComponentName(
        ModuleConfig.ETA_PACKAGE,
        ModuleConfig.ETA_ASSIST_ACTIVITY_CLASS,
    )

    private val dispatchLock = Any()

    private var lastDispatchUptime = NO_DISPATCH

    fun intent(): Intent = Intent(Intent.ACTION_ASSIST)
        .setComponent(assistComponent)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * @return true 表示本次触发已由 Eta 入口接管（含去重窗口内的重复触发），调用方必须吞掉原派发；
     *         false 表示未接管，调用方按原逻辑继续。
     */
    fun launch(
        context: Context,
        target: PowerAssistantTarget,
        logger: AgentLogger,
        source: String,
        now: Long = SystemClock.uptimeMillis(),
    ): Boolean {
        if (target != PowerAssistantTarget.ETA) return false
        if (!claimDispatch(now)) {
            logger.debug { "$source: 同一手势已派发 Eta 入口，忽略重复触发" }
            return true
        }
        return try {
            context.startActivity(intent())
            logger.info("$source: 已把手势派发给 Eta 助理入口")
            true
        } catch (exception: Exception) {
            releaseDispatch(now)
            logger.warn("$source: 启动 Eta 助理入口失败，回退原逻辑，type=${exception.safeLogType()}")
            false
        }
    }

    private fun claimDispatch(now: Long): Boolean = synchronized(dispatchLock) {
        if (now - lastDispatchUptime <= DISPATCH_DEDUP_MS) {
            false
        } else {
            lastDispatchUptime = now
            true
        }
    }

    private fun releaseDispatch(now: Long) {
        synchronized(dispatchLock) {
            // 只回滚自己占用的窗口，避免清掉另一条链路稍后占用的时间戳。
            if (lastDispatchUptime == now) {
                lastDispatchUptime = NO_DISPATCH
            }
        }
    }
}
