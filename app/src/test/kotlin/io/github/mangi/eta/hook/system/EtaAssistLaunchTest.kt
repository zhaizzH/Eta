package io.github.mangi.eta.hook.system

import android.app.Application
import android.content.Intent
import io.github.mangi.eta.config.PowerAssistantTarget
import io.github.mangi.eta.core.AgentLogger
import io.github.mangi.eta.core.ModuleConfig
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class EtaAssistLaunchTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val logger = RecordingLogger()

    @Test
    fun `非 Eta 目标不启动入口也不记触发日志`() {
        assertFalse(launchEta(target = PowerAssistantTarget.OEM, now = nextNow()))
        assertFalse(launchEta(target = PowerAssistantTarget.GEMINI, now = nextNow()))

        assertNull(shadowOf(context).nextStartedActivity)
        assertTrue(logger.infos.isEmpty())
    }

    @Test
    fun `Eta 目标启动助理入口并记一条触发日志`() {
        assertTrue(launchEta(target = PowerAssistantTarget.ETA, now = nextNow()))

        val started = requireNotNull(shadowOf(context).nextStartedActivity)
        assertEquals(Intent.ACTION_ASSIST, started.action)
        assertEquals(
            ModuleConfig.ETA_ASSIST_ACTIVITY_COMPONENT,
            started.component?.flattenToString(),
        )
        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK,
            started.flags and Intent.FLAG_ACTIVITY_NEW_TASK,
        )
        assertEquals(1, logger.infos.size)
        assertTrue(logger.infos.single().contains("SystemUI AssistManager"))
    }

    @Test
    fun `同一手势的重复触发只启动一次入口`() {
        val base = nextNow()
        assertTrue(launchEta(target = PowerAssistantTarget.ETA, now = base))
        assertNotNull(shadowOf(context).nextStartedActivity)

        // 去重窗口内由 SystemUI 与 system_server 先后命中同一次手势。
        assertTrue(launchEta(target = PowerAssistantTarget.ETA, now = base + 500L))
        assertNull(shadowOf(context).nextStartedActivity)

        assertTrue(launchEta(target = PowerAssistantTarget.ETA, now = base + 1_002L))
        assertNotNull(shadowOf(context).nextStartedActivity)
    }

    private fun launchEta(target: PowerAssistantTarget, now: Long): Boolean = EtaAssistLaunch.launch(
        context = context,
        target = target,
        logger = logger,
        source = "SystemUI AssistManager",
        now = now,
    )

    private class RecordingLogger : AgentLogger {
        val infos = mutableListOf<String>()

        override fun debug(message: () -> String) = Unit

        override fun info(message: String) {
            infos += message
        }

        override fun warn(message: String) = Unit

        override fun error(message: String, throwable: Throwable?) = Unit
    }

    private companion object {
        private val clock = AtomicLong(1_000_000L)

        /** 去重窗口是进程级状态，各用例用单调递增的时间点，避免执行顺序影响结果。 */
        fun nextNow(): Long = clock.addAndGet(10_000L)
    }
}
