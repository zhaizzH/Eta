package io.github.mangi.eta.ui.app

import io.github.mangi.eta.core.PublicStorageAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 公共目录授权入口的行为约定：专属页面缺失时逐级回退，未授权返回不自动重开详情页。
 */
class PublicStoragePermissionFlowTest {
    @Test
    fun allFilesAuthorizationFallsBackFromAppPageToGlobalPageThenAppDetails() {
        assertEquals(
            listOf(
                PublicStorageSettingsTarget.APP_ALL_FILES,
                PublicStorageSettingsTarget.ALL_FILES,
                PublicStorageSettingsTarget.APP_DETAILS,
            ),
            publicStorageSettingsTargets(PublicStorageAccess.ALL_FILES_SETTINGS),
        )
    }

    @Test
    fun appDetailsIsOnlyOpenedForAppDetailsState() {
        assertEquals(
            listOf(PublicStorageSettingsTarget.APP_DETAILS),
            publicStorageSettingsTargets(PublicStorageAccess.APP_DETAILS),
        )
        assertEquals(
            emptyList<PublicStorageSettingsTarget>(),
            publicStorageSettingsTargets(PublicStorageAccess.RUNTIME_REQUEST),
        )
        assertEquals(
            emptyList<PublicStorageSettingsTarget>(),
            publicStorageSettingsTargets(PublicStorageAccess.GRANTED),
        )
        assertEquals(
            emptyList<PublicStorageSettingsTarget>(),
            publicStorageSettingsTargets(PublicStorageAccess.RESTRICTED),
        )
    }

    @Test
    fun missingSettingsActivityFallsBackToTheNextTarget() {
        val attempted = mutableListOf<PublicStorageSettingsTarget>()
        val launched = launchWithFallback(
            publicStorageSettingsTargets(PublicStorageAccess.ALL_FILES_SETTINGS),
        ) { target ->
            attempted += target
            if (target == PublicStorageSettingsTarget.APP_ALL_FILES) {
                throw IllegalStateException("missing activity or context")
            }
        }

        assertEquals(PublicStorageSettingsTarget.ALL_FILES, launched)
        assertEquals(
            listOf(PublicStorageSettingsTarget.APP_ALL_FILES, PublicStorageSettingsTarget.ALL_FILES),
            attempted,
        )
    }

    @Test
    fun launchFailureAfterEveryFallbackReportsNoTarget() {
        val launched = launchWithFallback(
            publicStorageSettingsTargets(PublicStorageAccess.APP_DETAILS),
        ) { target ->
            if (target == PublicStorageSettingsTarget.APP_DETAILS) {
                throw SecurityException("system page unavailable")
            }
        }

        assertNull(launched)
    }

    @Test
    fun firstAvailableTargetWinsWithoutTryingFallbacks() {
        val attempted = mutableListOf<PublicStorageSettingsTarget>()
        val launched = launchWithFallback(
            publicStorageSettingsTargets(PublicStorageAccess.APP_DETAILS),
        ) { target -> attempted += target }

        assertEquals(PublicStorageSettingsTarget.APP_DETAILS, launched)
        assertEquals(listOf(PublicStorageSettingsTarget.APP_DETAILS), attempted)
    }
}
