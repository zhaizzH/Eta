package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 公共目录挂载在会话建立时固定；授权变化后只提示重新打开，不自动结束会话。
 */
class UserTerminalStorageStalenessTest {
    private fun session(alive: Boolean, granted: Boolean) = TerminalSessionUi(
        id = "session-1",
        environment = TerminalEnvironment.DEBIAN,
        cwd = "/workspace",
        alive = alive,
        publicStorageGranted = granted,
    )

    @Test
    fun aliveSessionsOpenedBeforeAGrantChangeNeedReopen() {
        assertTrue(
            sessionsNeedReopenForPublicStorage(
                listOf(session(alive = true, granted = false)),
                publicStorageGranted = true,
            ),
        )
        assertTrue(
            sessionsNeedReopenForPublicStorage(
                listOf(session(alive = true, granted = true)),
                publicStorageGranted = false,
            ),
        )
        assertFalse(
            sessionsNeedReopenForPublicStorage(
                listOf(session(alive = true, granted = true)),
                publicStorageGranted = true,
            ),
        )
    }

    @Test
    fun exitedSessionsAndEmptyTerminalsDoNotAskForAReopen() {
        assertFalse(
            sessionsNeedReopenForPublicStorage(
                listOf(session(alive = false, granted = false)),
                publicStorageGranted = true,
            ),
        )
        assertFalse(sessionsNeedReopenForPublicStorage(emptyList(), publicStorageGranted = false))
    }

    @Test
    fun manualReopenTargetsOnlySessionsOpenedUnderTheOtherGrant() {
        val staleGrant = TerminalSessionUi(
            id = "session-granted",
            environment = TerminalEnvironment.DEBIAN,
            cwd = "/workspace",
            publicStorageGranted = true,
        )
        val alreadyCurrent = TerminalSessionUi(
            id = "session-revoked",
            environment = TerminalEnvironment.DEBIAN,
            cwd = "/workspace",
            publicStorageGranted = false,
        )
        val exited = TerminalSessionUi(
            id = "session-exited",
            environment = TerminalEnvironment.DEBIAN,
            cwd = "/workspace",
            alive = false,
            publicStorageGranted = true,
        )

        val targets = sessionsNeedingReopenForPublicStorage(
            listOf(staleGrant, alreadyCurrent, exited),
            publicStorageGranted = false,
        )

        // 用户手动重开时只重建挂载已过期的会话，授权一致的会话与已退出会话不受影响。
        assertEquals(listOf("session-granted"), targets.map { it.id })
    }
}
