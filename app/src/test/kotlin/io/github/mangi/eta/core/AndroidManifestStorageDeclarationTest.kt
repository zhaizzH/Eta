package io.github.mangi.eta.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android 10 覆盖安装后无法申请公共目录授权，根因是安装包只声明了新版特殊权限。
 * 这里直接核对清单文件，保证旧版读写声明、旧版存储模式与新版特殊权限同时存在。
 */
class AndroidManifestStorageDeclarationTest {
    private val manifest: String by lazy {
        val workingDirectory = File(requireNotNull(System.getProperty("user.dir")))
        listOf(
            File(workingDirectory, "app/src/main/AndroidManifest.xml"),
            File(workingDirectory, "src/main/AndroidManifest.xml"),
        ).first { it.isFile }.readText()
    }

    private fun permissions(name: String): List<String> =
        Regex("""<uses-permission[^>]*android:name="${Regex.escape(name)}"[^>]*>""")
            .findAll(manifest)
            .map { it.value }
            .toList()

    @Test
    fun legacyReadWritePermissionsAreDeclaredUpToAndroid10() {
        listOf(
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
        ).forEach { name ->
            val declared = permissions(name)
            assertEquals("$name 只能声明一次", 1, declared.size)
            assertTrue(
                "$name 需要限定到 API 29",
                declared.single().contains("""android:maxSdkVersion="29""""),
            )
        }
    }

    @Test
    fun android11AndAboveKeepTheAllFilesSpecialPermission() {
        val declared = permissions("android.permission.MANAGE_EXTERNAL_STORAGE")
        assertEquals(1, declared.size)
        // 新版特殊权限必须对 API 30 及以上生效，不能带 maxSdkVersion。
        assertTrue(
            "MANAGE_EXTERNAL_STORAGE 不能限定版本上限",
            !declared.single().contains("maxSdkVersion"),
        )
    }

    @Test
    fun legacyStorageModelIsRequestedForTheApplication() {
        val application = Regex("""<application[\s\S]*?>""").find(manifest)?.value
            ?: error("清单缺少 application 节点")
        assertTrue(
            "需要 requestLegacyExternalStorage=true，否则 Android 10 即使在系统里给了权限仍按隔离存储处理",
            application.contains("""android:requestLegacyExternalStorage="true""""),
        )
    }
}
