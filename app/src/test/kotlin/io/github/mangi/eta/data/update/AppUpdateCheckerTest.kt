package io.github.mangi.eta.data.update

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {

    @Test
    fun newerPatchVersionIsNewer() {
        assertTrue(AppUpdateChecker.isNewer("3.0.7", "3.0.6"))
    }

    @Test
    fun sameVersionIsNotNewer() {
        assertFalse(AppUpdateChecker.isNewer("3.0.6", "3.0.6"))
    }

    @Test
    fun olderVersionIsNotNewer() {
        assertFalse(AppUpdateChecker.isNewer("3.0.5", "3.0.6"))
    }

    @Test
    fun missingSegmentsCountAsZero() {
        assertTrue(AppUpdateChecker.isNewer("3.1", "3.0.9"))
        assertFalse(AppUpdateChecker.isNewer("3.0", "3.0.1"))
    }

    @Test
    fun vPrefixIsIgnored() {
        assertTrue(AppUpdateChecker.isNewer("v3.1.0", "3.0.6"))
        assertFalse(AppUpdateChecker.isNewer("v3.0.6", "3.0.6"))
    }

    @Test
    fun debugSuffixIsIgnored() {
        assertFalse(AppUpdateChecker.isNewer("3.0.6", "3.0.6-debug"))
        assertTrue(AppUpdateChecker.isNewer("3.0.10", "3.0.9-debug"))
    }

    @Test
    fun buildMetadataIsIgnored() {
        assertFalse(AppUpdateChecker.isNewer("3.0.6", "3.0.6+a1b2c3d"))
        assertFalse(AppUpdateChecker.isNewer("3.0.6", "3.0.6-debug+a1b2c3d"))
        assertTrue(AppUpdateChecker.isNewer("3.0.7", "3.0.6+a1b2c3d"))
    }

    @Test
    fun primarySuccessWithSameVersionReportsLatestWithoutFallback() {
        ControlledServer { base, path ->
            when (path) {
                API_PATH -> FakeResponse(200, jsonHeaders, releaseJson(base, "v4.0.3"))
                else -> FakeResponse(404)
            }
        }.use { server ->
            val result = check("4.0.3", server)

            val upToDate = result as AppUpdateResult.UpToDate
            assertEquals("4.0.3", upToDate.release.version)
            assertEquals("${server.baseUrl}$RELEASE_TAG_PATH/v4.0.3", upToDate.release.url)
            assertEquals(listOf(API_PATH), server.paths())
        }
    }

    @Test
    fun primarySuccessWithOlderReleaseReportsLatest() {
        ControlledServer { base, path ->
            when (path) {
                API_PATH -> FakeResponse(200, jsonHeaders, releaseJson(base, "v4.0.2"))
                else -> FakeResponse(404)
            }
        }.use { server ->
            val result = check("4.0.3", server)

            assertEquals("4.0.2", (result as AppUpdateResult.UpToDate).release.version)
            assertEquals(listOf(API_PATH), server.paths())
        }
    }

    @Test
    fun primarySuccessWithNewerReleaseOffersRepositoryReleaseUrl() {
        ControlledServer { base, path ->
            when (path) {
                API_PATH -> FakeResponse(200, jsonHeaders, releaseJson(base, "v4.1.0"))
                else -> FakeResponse(404)
            }
        }.use { server ->
            val result = check("4.0.3", server)

            val update = result as AppUpdateResult.UpdateAvailable
            assertEquals("4.1.0", update.release.version)
            assertEquals("${server.baseUrl}$RELEASE_TAG_PATH/v4.1.0", update.release.url)
            assertEquals(listOf(API_PATH), server.paths())
        }
    }

    @Test
    fun currentVersionWithBuildSuffixMatchesSameRelease() {
        ControlledServer { base, path ->
            when (path) {
                API_PATH -> FakeResponse(200, jsonHeaders, releaseJson(base, "v4.0.3"))
                else -> FakeResponse(404)
            }
        }.use { server ->
            val result = AppUpdateChecker.check("4.0.3-debug+a1b2c3d", testSource(server.baseUrl), testClient())

            assertEquals("4.0.3", (result as AppUpdateResult.UpToDate).release.version)
        }
    }

    @Test
    fun forbiddenWithExhaustedQuotaFallsBackToReleasePage() {
        ControlledServer { base, path ->
            when (path) {
                API_PATH -> FakeResponse(
                    403,
                    jsonHeaders + listOf("X-RateLimit-Remaining" to "0", "X-RateLimit-Reset" to "1900000000"),
                    """{"message":"API rate limit exceeded"}""",
                )
                "/zhaizzH/Eta/releases/latest" ->
                    FakeResponse(302, listOf("Location" to "/zhaizzH/Eta/releases/tag/v4.0.3"))
                RELEASE_TAG_PATH + "/v4.0.3" -> FakeResponse(200, htmlHeaders, "<html></html>")
                else -> FakeResponse(404)
            }
        }.use { server ->
            val result = check("4.0.3", server)

            val upToDate = result as AppUpdateResult.UpToDate
            assertEquals("4.0.3", upToDate.release.version)
            assertEquals("${server.baseUrl}$RELEASE_TAG_PATH/v4.0.3", upToDate.release.url)
            assertEquals(
                listOf(API_PATH, "/zhaizzH/Eta/releases/latest", RELEASE_TAG_PATH + "/v4.0.3"),
                server.paths(),
            )
        }
    }

    @Test
    fun tooManyRequestsFallsBackToReleasePageAndOffersNewerVersion() {
        ControlledServer { base, path ->
            when (path) {
                API_PATH -> FakeResponse(429, listOf("Retry-After" to "60"), """{"message":"Too many requests"}""")
                "/zhaizzH/Eta/releases/latest" ->
                    FakeResponse(302, listOf("Location" to "$base$RELEASE_TAG_PATH/v4.1.0"))
                RELEASE_TAG_PATH + "/v4.1.0" -> FakeResponse(200, htmlHeaders, "<html></html>")
                else -> FakeResponse(404)
            }
        }.use { server ->
            val result = check("4.0.3", server)

            val update = result as AppUpdateResult.UpdateAvailable
            assertEquals("4.1.0", update.release.version)
            assertEquals("${server.baseUrl}$RELEASE_TAG_PATH/v4.1.0", update.release.url)
            assertEquals(3, server.paths().size)
        }
    }

    @Test
    fun plainForbiddenIsNotTreatedAsRateLimit() {
        ControlledServer { base, path ->
            when (path) {
                API_PATH -> FakeResponse(
                    403,
                    jsonHeaders + listOf("X-RateLimit-Remaining" to "42"),
                    """{"message":"Forbidden"}""",
                )
                else -> FakeResponse(200, jsonHeaders, releaseJson(base, "v9.9.9"))
            }
        }.use { server ->
            val result = check("4.0.3", server)

            val failed = result as AppUpdateResult.Failed
            assertEquals(AppUpdateFailure.HTTP_ERROR, failed.failure)
            assertEquals(403, failed.httpCode)
            assertNull(failed.fallbackFailure)
            assertEquals(listOf(API_PATH), server.paths())
        }
    }

    @Test
    fun missingReleaseEndsCheckWithoutFallback() {
        ControlledServer { _, _ -> FakeResponse(404) }.use { server ->
            val result = check("4.0.3", server)

            val failed = result as AppUpdateResult.Failed
            assertEquals(AppUpdateFailure.HTTP_ERROR, failed.failure)
            assertEquals(404, failed.httpCode)
            assertNull(failed.fallbackFailure)
            assertEquals(listOf(API_PATH), server.paths())
        }
    }

    @Test
    fun unparsableResponseEndsCheckAsInvalidResponse() {
        ControlledServer { _, _ -> FakeResponse(200, htmlHeaders, "<html>not json</html>") }.use { server ->
            val result = check("4.0.3", server)

            val failed = result as AppUpdateResult.Failed
            assertEquals(AppUpdateFailure.INVALID_RESPONSE, failed.failure)
            assertNull(failed.fallbackFailure)
            assertEquals(listOf(API_PATH), server.paths())
        }
    }

    @Test
    fun releaseLinkOutsideRepositoryIsRejectedWithoutFallback() {
        ControlledServer { base, path ->
            when (path) {
                API_PATH -> FakeResponse(200, jsonHeaders, """{"tag_name":"v4.0.3","html_url":"$base/other/Eta/releases/tag/v4.0.3"}""")
                else -> FakeResponse(200, jsonHeaders, releaseJson(base, "v9.9.9"))
            }
        }.use { server ->
            val result = check("4.0.3", server)

            val failed = result as AppUpdateResult.Failed
            assertEquals(AppUpdateFailure.UNTRUSTED_SOURCE, failed.failure)
            assertNull(failed.fallbackFailure)
            assertEquals(listOf(API_PATH), server.paths())
        }
    }

    @Test
    fun unreachableServiceEndsCheckAsNetworkFailureAndAllowsRetry() {
        val source = testSource("http://127.0.0.1:${closedPort()}")

        val first = AppUpdateChecker.check("4.0.3", source, testClient())
        val second = AppUpdateChecker.check("4.0.3", source, testClient())

        assertEquals(AppUpdateFailure.NETWORK, (first as AppUpdateResult.Failed).failure)
        assertEquals(AppUpdateFailure.NETWORK, (second as AppUpdateResult.Failed).failure)
    }

    @Test
    fun silentServiceEndsCheckAsNetworkFailure() {
        val arrived = CountDownLatch(1)
        ControlledServer { base, _ ->
            arrived.countDown()
            Thread.sleep(1_500)
            FakeResponse(200, jsonHeaders, releaseJson(base, "v4.0.3"))
        }.use { server ->
            val result = AppUpdateChecker.check("4.0.3", testSource(server.baseUrl), testClient(readTimeoutMillis = 250))

            assertEquals(AppUpdateFailure.NETWORK, (result as AppUpdateResult.Failed).failure)
            assertTrue(arrived.await(1, TimeUnit.SECONDS))
        }
    }

    @Test
    fun fallbackToLoginPageStopsWithoutReportingLatest() {
        ControlledServer { base, path ->
            when (path) {
                API_PATH -> rateLimitedForbidden()
                "/zhaizzH/Eta/releases/latest" ->
                    FakeResponse(302, listOf("Location" to "$base/login?return_to=%2FzhaizzH%2FEta%2Freleases"))
                else -> FakeResponse(200, htmlHeaders, "<html>sign in</html>")
            }
        }.use { server ->
            val result = check("4.0.3", server)

            val failed = result as AppUpdateResult.Failed
            assertEquals(AppUpdateFailure.RATE_LIMITED, failed.failure)
            assertEquals(AppUpdateFailure.UNTRUSTED_SOURCE, failed.fallbackFailure)
            assertFalse(server.paths().any { it.startsWith("/login") })
            assertEquals(2, server.paths().size)
        }
    }

    @Test
    fun fallbackToAnotherHostIsNotFollowed() {
        ControlledServer { _, path ->
            when (path) {
                API_PATH -> rateLimitedForbidden()
                "/zhaizzH/Eta/releases/latest" ->
                    FakeResponse(302, listOf("Location" to "https://evil.example/zhaizzH/Eta/releases/tag/v4.0.3"))
                else -> FakeResponse(200, htmlHeaders, "<html></html>")
            }
        }.use { server ->
            val result = check("4.0.3", server)

            val failed = result as AppUpdateResult.Failed
            assertEquals(AppUpdateFailure.RATE_LIMITED, failed.failure)
            assertEquals(AppUpdateFailure.UNTRUSTED_SOURCE, failed.fallbackFailure)
            assertEquals(2, server.paths().size)
        }
    }

    @Test
    fun fallbackToAnotherRepositoryStops() {
        ControlledServer { _, path ->
            when (path) {
                API_PATH -> rateLimitedForbidden()
                "/zhaizzH/Eta/releases/latest" ->
                    FakeResponse(302, listOf("Location" to "/other/Eta/releases/tag/v4.0.3"))
                else -> FakeResponse(200, htmlHeaders, "<html></html>")
            }
        }.use { server ->
            val result = check("4.0.3", server)

            val failed = result as AppUpdateResult.Failed
            assertEquals(AppUpdateFailure.UNTRUSTED_SOURCE, failed.fallbackFailure)
            assertEquals(2, server.paths().size)
        }
    }

    @Test
    fun fallbackToInvalidTagStopsWithoutReportingLatest() {
        ControlledServer { _, path ->
            when (path) {
                API_PATH -> rateLimitedForbidden()
                "/zhaizzH/Eta/releases/latest" ->
                    FakeResponse(302, listOf("Location" to "/zhaizzH/Eta/releases/tag/nightly"))
                else -> FakeResponse(200, htmlHeaders, "<html></html>")
            }
        }.use { server ->
            val result = check("4.0.3", server)

            val failed = result as AppUpdateResult.Failed
            assertEquals(AppUpdateFailure.UNTRUSTED_SOURCE, failed.fallbackFailure)
        }
    }

    @Test
    fun fallbackRedirectLoopStopsAfterBoundedHops() {
        ControlledServer { _, path ->
            when {
                path == API_PATH -> rateLimitedForbidden()
                else -> FakeResponse(302, listOf("Location" to "/zhaizzH/Eta/releases/latest"))
            }
        }.use { server ->
            val result = check("4.0.3", server)

            val failed = result as AppUpdateResult.Failed
            assertEquals(AppUpdateFailure.RATE_LIMITED, failed.failure)
            assertEquals(AppUpdateFailure.UNTRUSTED_SOURCE, failed.fallbackFailure)
            assertTrue(server.paths().size in 2..8)
        }
    }

    @Test
    fun fallbackPageOnPlainHttpIsNotFetchedForHttpsSource() {
        ControlledServer { base, path ->
            when (path) {
                API_PATH -> rateLimitedForbidden()
                "/zhaizzH/Eta/releases/latest" ->
                    FakeResponse(302, listOf("Location" to "$base$RELEASE_TAG_PATH/v4.0.3"))
                else -> FakeResponse(200, htmlHeaders, "<html></html>")
            }
        }.use { server ->
            val result = AppUpdateChecker.check(
                "4.0.3",
                testSource(server.baseUrl, httpsOnly = true),
                testClient(),
            )

            val failed = result as AppUpdateResult.Failed
            assertEquals(AppUpdateFailure.RATE_LIMITED, failed.failure)
            assertEquals(AppUpdateFailure.UNTRUSTED_SOURCE, failed.fallbackFailure)
            // 与生产同源的 HTTPS 约束下，明文发行页连请求都不会发起。
            assertEquals(listOf(API_PATH), server.paths())
        }
    }

    @Test
    fun repeatedTapsDoNotRunConcurrentChecks() {
        val arrived = CountDownLatch(1)
        ControlledServer { base, _ ->
            arrived.countDown()
            Thread.sleep(400)
            FakeResponse(200, jsonHeaders, releaseJson(base, "v4.0.3"))
        }.use { server ->
            val source = testSource(server.baseUrl)
            val first = AtomicReference<AppUpdateResult?>()
            val worker = Thread { first.set(AppUpdateChecker.check("4.0.3", source, testClient())) }
            worker.start()
            assertTrue(arrived.await(2, TimeUnit.SECONDS))

            val second = AppUpdateChecker.check("4.0.3", source, testClient())

            worker.join(5_000)
            assertEquals(AppUpdateResult.CheckInProgress, second)
            assertTrue(first.get() is AppUpdateResult.UpToDate)
            assertEquals(listOf(API_PATH), server.paths())
        }
    }

    @Test
    fun trustedReleaseVersionAcceptsOnlySameRepositoryHttpsTag() {
        assertEquals(
            "4.0.3",
            AppUpdateChecker.trustedReleaseVersion("https://github.com/zhaizzH/Eta/releases/tag/v4.0.3"),
        )
        assertNull(AppUpdateChecker.trustedReleaseVersion("http://github.com/zhaizzH/Eta/releases/tag/v4.0.3"))
        assertNull(AppUpdateChecker.trustedReleaseVersion("https://evil.example/zhaizzH/Eta/releases/tag/v4.0.3"))
        assertNull(AppUpdateChecker.trustedReleaseVersion("https://github.com:8443/zhaizzH/Eta/releases/tag/v4.0.3"))
        assertNull(AppUpdateChecker.trustedReleaseVersion("https://api.github.com/repos/zhaizzH/Eta/releases/latest"))
        assertNull(AppUpdateChecker.trustedReleaseVersion("https://github.com/other/Eta/releases/tag/v4.0.3"))
        assertNull(AppUpdateChecker.trustedReleaseVersion("https://github.com/zhaizzH/Eta/releases/tag/nightly"))
        assertNull(AppUpdateChecker.trustedReleaseVersion("https://github.com/zhaizzH/Eta/releases/tag/4.0.3"))
        assertNull(AppUpdateChecker.trustedReleaseVersion("https://github.com/zhaizzH/Eta/releases/tag/v4.0.3/extra"))
        assertNull(AppUpdateChecker.trustedReleaseVersion("https://github.com/zhaizzH/Eta/releases/tag/v4.0.3?tab=readme"))
        assertNull(AppUpdateChecker.trustedReleaseVersion("https://github.com/login?return_to=%2FzhaizzH%2FEta"))
        assertNull(AppUpdateChecker.trustedReleaseVersion("https://user:pw@github.com/zhaizzH/Eta/releases/tag/v4.0.3"))
        assertNull(AppUpdateChecker.trustedReleaseVersion("not a url"))
    }

    private fun check(currentVersion: String, server: ControlledServer): AppUpdateResult =
        AppUpdateChecker.check(currentVersion, testSource(server.baseUrl), testClient())

    private fun testSource(baseUrl: String, httpsOnly: Boolean = false) = AppUpdateSource(
        apiUrl = "$baseUrl$API_PATH",
        webLatestUrl = "$baseUrl/zhaizzH/Eta/releases/latest",
        releasePageUrl = "$baseUrl/zhaizzH/Eta/releases",
        trustedHost = "127.0.0.1",
        repositoryPath = "/zhaizzH/Eta",
        httpsOnly = httpsOnly,
    )

    private fun testClient(readTimeoutMillis: Long = 2_000): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(readTimeoutMillis, TimeUnit.MILLISECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()

    private fun closedPort(): Int =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun releaseJson(baseUrl: String, tag: String): String =
        """{"tag_name":"$tag","html_url":"$baseUrl$RELEASE_TAG_PATH/$tag"}"""

    private fun rateLimitedForbidden(): FakeResponse = FakeResponse(
        403,
        jsonHeaders + listOf("X-RateLimit-Remaining" to "0"),
        """{"message":"API rate limit exceeded"}""",
    )

    private class FakeResponse(
        val code: Int,
        val headers: List<Pair<String, String>> = emptyList(),
        body: String = "",
    ) {
        val bodyBytes: ByteArray = body.toByteArray(Charsets.UTF_8)
    }

    private class ControlledServer(
        private val handler: (baseUrl: String, path: String) -> FakeResponse,
    ) : Closeable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newCachedThreadPool()
        private val recorded = CopyOnWriteArrayList<String>()
        val baseUrl: String = "http://127.0.0.1:${server.localPort}"

        init {
            executor.submit {
                while (!server.isClosed) {
                    val socket = try {
                        server.accept()
                    } catch (_: IOException) {
                        break
                    }
                    executor.submit {
                        try {
                            socket.use { handle(it) }
                        } catch (_: Exception) {
                            // 客户端超时或主动关闭连接属于测试内的正常中断。
                        }
                    }
                }
            }
        }

        private fun handle(socket: Socket) {
            val input = socket.getInputStream()
            val requestLine = readLineCrLf(input) ?: return
            val path = requestLine.split(' ').getOrNull(1) ?: return
            while (true) {
                val line = readLineCrLf(input) ?: break
                if (line.isEmpty()) break
            }
            recorded += path
            val response = handler(baseUrl, path)
            val head = buildString {
                append("HTTP/1.1 ${response.code} ${reasonPhrase(response.code)}\r\n")
                for ((name, value) in response.headers) {
                    append("$name: $value\r\n")
                }
                append("Content-Length: ${response.bodyBytes.size}\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }.toByteArray(Charsets.US_ASCII)
            val output = socket.getOutputStream()
            output.write(head)
            output.write(response.bodyBytes)
            output.flush()
        }

        fun paths(): List<String> = recorded.toList()

        override fun close() {
            runCatching { server.close() }
            executor.shutdownNow()
        }

        private fun reasonPhrase(code: Int): String = when (code) {
            200 -> "OK"
            302 -> "Found"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            else -> "Status"
        }

        private fun readLineCrLf(input: InputStream): String? {
            val builder = StringBuilder()
            while (true) {
                val byte = input.read()
                if (byte == -1) return if (builder.isEmpty()) null else builder.toString()
                if (byte == '\n'.code) {
                    if (builder.isNotEmpty() && builder[builder.length - 1] == '\r') {
                        builder.setLength(builder.length - 1)
                    }
                    return builder.toString()
                }
                builder.append(byte.toChar())
            }
        }
    }

    private companion object {
        const val API_PATH = "/repos/zhaizzH/Eta/releases/latest"
        const val RELEASE_TAG_PATH = "/zhaizzH/Eta/releases/tag"
        val jsonHeaders = listOf("Content-Type" to "application/json; charset=utf-8")
        val htmlHeaders = listOf("Content-Type" to "text/html; charset=utf-8")
    }
}
