package io.github.mangi.eta.hook.system

import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceInteractionSessionTargetsTest {
    @Test
    fun `在服务内部类里找到 Android 10 的会话入口签名`() {
        val target = requireNotNull(findShowSessionForActiveService(FakeVoiceInteractionManagerService::class.java))

        assertEquals(FakeVoiceInteractionManagerService.Stub::class.java, target.hostClass)
        assertEquals(4, target.parameterCount)
        assertEquals(Bundle::class.java, target.method.parameterTypes[0])
        assertEquals(Int::class.javaPrimitiveType, target.method.parameterTypes[1])
    }

    @Test
    fun `同时存在两种签名时优先本机基线的四参数签名`() {
        val target = requireNotNull(findShowSessionForActiveService(AmbiguousService::class.java))

        assertEquals(4, target.parameterCount)
    }

    @Test
    fun `没有会话入口时返回 null 且不误接同名方法`() {
        assertNull(findShowSessionForActiveService(EmptyService::class.java))
    }

    @Test
    fun `抽象声明没有函数体不算可接管入口`() {
        assertNull(findShowSessionForActiveService(AbstractStubHost::class.java))
    }

    private class FakeVoiceInteractionManagerService {
        @Suppress("unused")
        inner class Stub {
            fun showSessionForActiveService(
                args: Bundle,
                sourceFlags: Int,
                callback: Any?,
                activityToken: Any?,
            ): Boolean = false
        }
    }

    private class AmbiguousService {
        @Suppress("unused")
        inner class Stub {
            fun showSessionForActiveService(
                args: Bundle,
                sourceFlags: Int,
                callback: Any?,
                activityToken: Any?,
            ): Boolean = false

            fun showSessionForActiveService(
                args: Bundle,
                sourceFlags: Int,
                callback: Any?,
                activityToken: Any?,
                session: Any?,
            ): Boolean = false
        }
    }

    private class EmptyService {
        @Suppress("unused")
        fun showSessionForActiveService(args: String): Boolean = false
    }

    private interface AbstractStubHost {
        fun showSessionForActiveService(
            args: Bundle,
            sourceFlags: Int,
            callback: Any?,
            activityToken: Any?,
        ): Boolean
    }
}
