package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.terminal.TerminalEnvironment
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
}
