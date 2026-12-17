package io.github.mangi.eta.agent.voice

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class EtaAssistantOverlayClosePolicyTest {
    @Test
    fun closeSystemDialogsRightAfterEntryKeepsOverlay() {
        assertFalse(
            EtaAssistantOverlayService.shouldDismissOnCloseSystemDialogs(
                hasVisibleEntry = true,
                entryShownUptimeMs = 1_000L,
                nowUptimeMs = 1_000L,
            ),
        )
        assertFalse(
            EtaAssistantOverlayService.shouldDismissOnCloseSystemDialogs(
                hasVisibleEntry = true,
                entryShownUptimeMs = 1_000L,
                nowUptimeMs = 1_000L + EtaAssistantOverlayService.ENTRY_WAKE_GRACE_MS,
            ),
        )
    }

    @Test
    fun closeSystemDialogsWithoutVisibleEntryDoesNotTouchService() {
        assertFalse(
            EtaAssistantOverlayService.shouldDismissOnCloseSystemDialogs(
                hasVisibleEntry = false,
                entryShownUptimeMs = 1_000L,
                nowUptimeMs = 10_000L,
            ),
        )
        // 窗口还在创建时 entryShownUptimeMs 仍为 0，此时关服务会杀掉正在进行的唤起。
        assertFalse(
            EtaAssistantOverlayService.shouldDismissOnCloseSystemDialogs(
                hasVisibleEntry = true,
                entryShownUptimeMs = 0L,
                nowUptimeMs = 10_000L,
            ),
        )
    }

    @Test
    fun closeSystemDialogsAfterGraceWindowClosesOverlay() {
        assertTrue(
            EtaAssistantOverlayService.shouldDismissOnCloseSystemDialogs(
                hasVisibleEntry = true,
                entryShownUptimeMs = 1_000L,
                nowUptimeMs = 1_000L + EtaAssistantOverlayService.ENTRY_WAKE_GRACE_MS + 1L,
            ),
        )
    }
}
