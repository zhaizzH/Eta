package io.github.mangi.eta.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 公共目录能力判定：不同系统版本、允许、拒绝、撤销与受限状态。
 * 判定同时说明下一步动作，权限健康页、工作区与共享目录共用同一结果。
 */
class PublicStorageAccessTest {
    private fun access(
        sdkInt: Int,
        runtimeGranted: Boolean = false,
        legacyStorageActive: Boolean = true,
        publicStorageReadable: Boolean = true,
        allFilesManager: Boolean = false,
        canRequestAgain: Boolean = true,
        publicStorageWritable: Boolean = publicStorageReadable,
    ): PublicStorageAccess = resolvePublicStorageAccess(
        sdkInt = sdkInt,
        runtimeGranted = runtimeGranted,
        legacyStorageActive = legacyStorageActive,
        publicStorageReadable = publicStorageReadable,
        allFilesManager = allFilesManager,
        canRequestAgain = canRequestAgain,
        publicStorageWritable = publicStorageWritable,
    )

    @Test
    fun android11AndAboveKeepUsingTheAllFilesSpecialGrant() {
        assertEquals(PublicStorageAccess.ALL_FILES_SETTINGS, access(sdkInt = 30))
        assertEquals(PublicStorageAccess.ALL_FILES_SETTINGS, access(sdkInt = 34))
        assertEquals(PublicStorageAccess.GRANTED, access(sdkInt = 30, allFilesManager = true))
        assertEquals(PublicStorageAccess.GRANTED, access(sdkInt = 34, allFilesManager = true))
        // 运行时读写权限在 Android 11 起已不参与公共目录判定。
        assertEquals(PublicStorageAccess.ALL_FILES_SETTINGS, access(sdkInt = 33, runtimeGranted = true))
    }

    @Test
    fun android10AsksForRuntimeStorageAccessWhenItCanStillShowTheDialog() {
        assertEquals(PublicStorageAccess.RUNTIME_REQUEST, access(sdkInt = 29, canRequestAgain = true))
        assertEquals(PublicStorageAccess.RUNTIME_REQUEST, access(sdkInt = 29, runtimeGranted = false, canRequestAgain = true))
    }

    @Test
    fun android10GuidesToAppDetailsWhenTheDialogCannotShowAgain() {
        assertEquals(PublicStorageAccess.APP_DETAILS, access(sdkInt = 29, canRequestAgain = false))
    }

    @Test
    fun android10IsGrantedOnlyWhenLegacyStorageIsActuallyInEffect() {
        assertEquals(
            PublicStorageAccess.GRANTED,
            access(sdkInt = 29, runtimeGranted = true, legacyStorageActive = true, publicStorageReadable = true),
        )
        assertEquals(
            PublicStorageAccess.RESTRICTED,
            access(sdkInt = 29, runtimeGranted = true, legacyStorageActive = false, publicStorageReadable = true),
        )
        assertEquals(
            PublicStorageAccess.RESTRICTED,
            access(sdkInt = 29, runtimeGranted = true, legacyStorageActive = true, publicStorageReadable = false),
        )
    }

    @Test
    fun android10RequiresPublicStorageToBeBothReadableAndWritable() {
        assertEquals(
            PublicStorageAccess.RESTRICTED,
            access(
                sdkInt = 29,
                runtimeGranted = true,
                legacyStorageActive = true,
                publicStorageReadable = true,
                publicStorageWritable = false,
            ),
        )
        assertEquals(
            PublicStorageAccess.RESTRICTED,
            access(
                sdkInt = 29,
                runtimeGranted = true,
                legacyStorageActive = true,
                publicStorageReadable = false,
                publicStorageWritable = true,
            ),
        )
        assertEquals(
            PublicStorageAccess.GRANTED,
            access(
                sdkInt = 29,
                runtimeGranted = true,
                legacyStorageActive = true,
                publicStorageReadable = true,
                publicStorageWritable = true,
            ),
        )
    }

    @Test
    fun revokingTheGrantReturnsToTheUnauthorizedState() {
        val granted = access(sdkInt = 29, runtimeGranted = true, legacyStorageActive = true, publicStorageReadable = true)
        val revoked = access(sdkInt = 29, runtimeGranted = false, legacyStorageActive = true, publicStorageReadable = false)
        assertEquals(PublicStorageAccess.GRANTED, granted)
        assertEquals(PublicStorageAccess.RUNTIME_REQUEST, revoked)
    }
}
