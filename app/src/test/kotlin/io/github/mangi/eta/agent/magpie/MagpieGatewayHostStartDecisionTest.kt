package io.github.mangi.eta.agent.magpie

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 启动前置判定：托管实例、外部实例与未就绪状态都不允许再起第二个进程。 */
class MagpieGatewayHostStartDecisionTest {

    @Test
    fun managedInstanceIsNeverStartedTwice() {
        val managed = MagpieHostSnapshot(
            runState = MagpieRunState.RUNNING_MANAGED,
            gatewayReachable = true,
            installed = true,
            environmentReady = true,
        )

        assertEquals(MagpieStartDecision.ALREADY_RUNNING, magpieStartDecision(managed))
        // 进程还在但网关没就绪：不重复启动，也不假装成功。
        assertEquals(
            MagpieStartDecision.ALREADY_NOT_READY,
            magpieStartDecision(managed.copy(gatewayReachable = false)),
        )
    }

    @Test
    fun externalInstanceIsLeftRunning() {
        val external = MagpieHostSnapshot(
            runState = MagpieRunState.RUNNING_EXTERNAL,
            gatewayReachable = true,
            webUiReachable = true,
            installed = true,
            environmentReady = true,
        )

        assertEquals(MagpieStartDecision.EXTERNAL_RUNNING, magpieStartDecision(external))
    }

    @Test
    fun prerequisitesAreReportedBeforeStarting() {
        val ready = MagpieHostSnapshot(installed = true, environmentReady = true)

        assertEquals(MagpieStartDecision.START, magpieStartDecision(ready))
        assertEquals(MagpieStartDecision.ROOT_REQUIRED, magpieStartDecision(ready.copy(requiresRoot = true)))
        assertEquals(
            MagpieStartDecision.ENVIRONMENT_NOT_READY,
            magpieStartDecision(ready.copy(environmentReady = false)),
        )
        assertEquals(MagpieStartDecision.NOT_INSTALLED, magpieStartDecision(ready.copy(installed = false)))
    }

    @Test
    fun exhaustedProbeReportsNotReadyInsteadOfSuccess() = runBlocking {
        var probes = 0
        val readiness = awaitMagpieStartReadiness(
            attempts = 3,
            intervalMs = 0,
            probeGateway = { probes++; false },
            stillRunning = { true },
        )

        // 探测次数用尽但进程还活着：既不是成功也不是提前退出，界面据此保留停止入口。
        assertEquals(MagpieStartReadiness.NOT_READY, readiness)
        assertEquals(3, probes)
    }

    @Test
    fun processExitDuringWarmupIsReportedSeparatelyFromNotReady() = runBlocking {
        val readiness = awaitMagpieStartReadiness(
            attempts = 3,
            intervalMs = 0,
            probeGateway = { false },
            stillRunning = { false },
        )

        assertEquals(MagpieStartReadiness.EXITED_EARLY, readiness)
    }

    @Test
    fun readinessStopsProbingAsSoonAsTheModelListAnswers() = runBlocking {
        var probes = 0
        var livenessChecks = 0
        val readiness = awaitMagpieStartReadiness(
            attempts = 5,
            intervalMs = 0,
            probeGateway = { probes++; probes == 2 },
            stillRunning = { livenessChecks++; true },
        )

        assertEquals(MagpieStartReadiness.READY, readiness)
        assertEquals("网关应答后不再继续探测", 2, probes)
        assertEquals("已就绪就不再复查进程", 1, livenessChecks)
    }

    @Test
    fun cancellationDuringTheReadinessWaitIsNotSwallowed() = runBlocking {
        val probing = CompletableDeferred<Unit>()
        var outcome: MagpieStartReadiness? = null
        var cancellation: Throwable? = null
        val job = launch {
            try {
                outcome = awaitMagpieStartReadiness(
                    attempts = 5,
                    intervalMs = 60_000,
                    probeGateway = { probing.complete(Unit); false },
                    stillRunning = { true },
                )
            } catch (error: CancellationException) {
                cancellation = error
                throw error
            }
        }
        probing.await()
        job.cancelAndJoin()

        assertTrue("取消必须结束等待协程", job.isCancelled)
        assertNull("取消不能被当成未就绪返回", outcome)
        assertNotNull("取消异常应原样向上传播", cancellation)
    }

    @Test
    fun webUiEntryRequiresBothARunningInstanceAndAnAnsweringPort() {
        val managed = MagpieHostSnapshot(
            runState = MagpieRunState.RUNNING_MANAGED,
            gatewayReachable = true,
            webUiReachable = true,
        )
        assertTrue(magpieWebUiAvailable(managed))
        // 网关端口通了不代表管理页端口通了；这一个入口要有应答才开。
        assertFalse(magpieWebUiAvailable(managed.copy(webUiReachable = false)))
        assertFalse(magpieWebUiAvailable(managed.copy(runState = MagpieRunState.STOPPED)))
        // 外部实例只要管理页端口应答也能打开，网关端口是否应答不影响这一个入口。
        assertTrue(
            magpieWebUiAvailable(
                managed.copy(runState = MagpieRunState.RUNNING_EXTERNAL, gatewayReachable = false),
            ),
        )
    }
}
