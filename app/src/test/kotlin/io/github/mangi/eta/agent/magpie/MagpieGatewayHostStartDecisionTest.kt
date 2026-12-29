package io.github.mangi.eta.agent.magpie

import org.junit.Assert.assertEquals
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
}
