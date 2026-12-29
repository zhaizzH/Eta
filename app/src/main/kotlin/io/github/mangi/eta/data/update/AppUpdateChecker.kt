package io.github.mangi.eta.data.update

import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

/** GitHub 最新 Release 信息，[version] 已去掉 tag 的 v 前缀。 */
internal data class AppLatestRelease(
    val version: String,
    val url: String,
)

/** 更新检查失败的分类，设置页据此给出可理解的原因并允许重试。 */
internal enum class AppUpdateFailure {
    /** GitHub 接口配额受限（HTTP 429 或带限流证据的 403），且网页回退未取得可信版本。 */
    RATE_LIMITED,

    /** 无法连接、断网或超时。 */
    NETWORK,

    /** HTTP 非成功响应（普通 403、404 等）。 */
    HTTP_ERROR,

    /** 响应无法解析成可信版本。 */
    INVALID_RESPONSE,

    /** 来源校验失败：登录页、非 HTTPS、跨主机、其他仓库、无效标签或跳转次数超限。 */
    UNTRUSTED_SOURCE,
}

internal sealed interface AppUpdateResult {
    /** 可信来源给出比当前版本更新的版本。 */
    data class UpdateAvailable(val release: AppLatestRelease) : AppUpdateResult

    /** 可信来源确认当前版本已是最新。 */
    data class UpToDate(val release: AppLatestRelease) : AppUpdateResult

    /** 两个来源都未能给出可信版本。[fallbackFailure] 非空表示网页回退也失败过。 */
    data class Failed(
        val failure: AppUpdateFailure,
        val httpCode: Int? = null,
        val resetAtMillis: Long? = null,
        val fallbackFailure: AppUpdateFailure? = null,
        val fallbackHttpCode: Int? = null,
    ) : AppUpdateResult

    /** 已有检查在进行，本次触发不再发起并发请求。 */
    data object CheckInProgress : AppUpdateResult
}

/** 移植分支自己的仓库，是两条更新检查路径共用的唯一来源。 */
private const val REPOSITORY_PATH = "/zhaizzH/Eta"
private const val TRUSTED_HOST = "github.com"

/**
 * 更新检查的受信来源。[GITHUB] 指向移植分支自己的仓库；单元测试用同一结构指向本地受控服务。
 */
internal data class AppUpdateSource(
    val apiUrl: String,
    val webLatestUrl: String,
    val trustedHost: String,
    val repositoryPath: String,
    /** 生产来源只接受 HTTPS 默认端口，避免跳转被降级。 */
    val httpsOnly: Boolean = true,
) {
    companion object {
        val GITHUB = AppUpdateSource(
            apiUrl = "https://api.github.com/repos$REPOSITORY_PATH/releases/latest",
            webLatestUrl = "https://$TRUSTED_HOST$REPOSITORY_PATH/releases/latest",
            trustedHost = TRUSTED_HOST,
            repositoryPath = REPOSITORY_PATH,
            httpsOnly = true,
        )
    }
}

/**
 * 应用更新检查：读取 GitHub 最新 Release 并与当前版本比较。
 *
 * 版本号遵循发版流程的 v 前缀 + 点分数字约定（v3.0.6），比较按段进行：两段都是数字时
 * 按数值比较，否则按字符串比较。当前版本的构建类型后缀（-debug）与 CI 构建元数据（+提交号）不参与比较。
 *
 * 主路径只调用 GitHub 最新正式发行 API。仅当 HTTP 429 或带限流证据的 HTTP 403 才自动回退一次
 * 同仓库最新发行网页；回退不跟随不可信跳转，只从同仓库正式发行标签地址取版本，不解析页面文案。
 * 两条路径共用同一比较逻辑，所有失败都转成 [AppUpdateResult.Failed]，由界面提示并可重试。
 * Magpie 自身的更新源（MagpieReleaseResolver）与本检查器无关。
 */
internal object AppUpdateChecker {

    /** 两个来源都不可用时，界面仍可提供给用户手动查看的固定发行页入口。 */
    const val RELEASE_PAGE_URL = "https://$TRUSTED_HOST$REPOSITORY_PATH/releases"

    fun check(currentVersion: String): AppUpdateResult = check(currentVersion, AppUpdateSource.GITHUB, client)

    internal fun check(
        currentVersion: String,
        source: AppUpdateSource,
        client: OkHttpClient,
    ): AppUpdateResult {
        // 连续点击或并发调用只允许一次检查在跑，其余直接返回。
        if (!checkInFlight.compareAndSet(false, true)) return AppUpdateResult.CheckInProgress
        try {
            // 跳转必须由本检查器逐跳校验，禁止 OkHttp 自动跟随。
            val callClient = client.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
            val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CHECK_TIMEOUT_MILLIS)
            return when (val primary = fetchLatestRelease(callClient, source, deadlineNanos)) {
                is FetchOutcome.Success -> compare(currentVersion, primary.release)
                is FetchOutcome.Failure -> when {
                    primary.failure != AppUpdateFailure.RATE_LIMITED -> AppUpdateResult.Failed(
                        failure = primary.failure,
                        httpCode = primary.httpCode,
                        resetAtMillis = primary.resetAtMillis,
                    )
                    else -> when (val fallback = fetchLatestFromReleasePage(callClient, source, deadlineNanos)) {
                        is FetchOutcome.Success -> compare(currentVersion, fallback.release)
                        is FetchOutcome.Failure -> AppUpdateResult.Failed(
                            failure = AppUpdateFailure.RATE_LIMITED,
                            httpCode = primary.httpCode,
                            resetAtMillis = primary.resetAtMillis,
                            fallbackFailure = fallback.failure,
                            fallbackHttpCode = fallback.httpCode,
                        )
                    }
                }
            }
        } finally {
            checkInFlight.set(false)
        }
    }

    fun isNewer(latest: String, current: String): Boolean {
        val latestParts = latest.removePrefix("v").split('.')
        val currentParts =
            current.removePrefix("v").substringBefore('+').substringBefore('-').split('.')
        for (index in 0 until maxOf(latestParts.size, currentParts.size)) {
            val latestPart = latestParts.getOrNull(index) ?: "0"
            val currentPart = currentParts.getOrNull(index) ?: "0"
            val latestNumber = latestPart.toIntOrNull()
            val currentNumber = currentPart.toIntOrNull()
            if (latestNumber != null && currentNumber != null) {
                if (latestNumber != currentNumber) return latestNumber > currentNumber
            } else {
                val compared = latestPart.compareTo(currentPart)
                if (compared != 0) return compared > 0
            }
        }
        return false
    }

    /**
     * 从同仓库正式发行标签地址取版本号；协议、主机、端口、仓库路径、标签格式任一不符都返回 null。
     */
    internal fun trustedReleaseVersion(
        url: String,
        source: AppUpdateSource = AppUpdateSource.GITHUB,
    ): String? = parseHttpUrl(url)?.let { trustedReleaseVersion(it, source) }

    private fun compare(currentVersion: String, release: AppLatestRelease): AppUpdateResult =
        if (isNewer(release.version, currentVersion)) {
            AppUpdateResult.UpdateAvailable(release)
        } else {
            AppUpdateResult.UpToDate(release)
        }

    private fun fetchLatestRelease(
        client: OkHttpClient,
        source: AppUpdateSource,
        deadlineNanos: Long,
    ): FetchOutcome {
        val request = Request.Builder()
            .url(source.apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", USER_AGENT)
            .build()
        val response = execute(client, request, deadlineNanos)
            ?: return FetchOutcome.Failure(AppUpdateFailure.NETWORK)
        response.use { release ->
            if (!release.isSuccessful) {
                return failureFromResponse(release, bodyText(release))
            }
            val json = runCatching { JSONObject(bodyText(release)) }.getOrNull()
                ?: return FetchOutcome.Failure(AppUpdateFailure.INVALID_RESPONSE)
            val tag = json.optString("tag_name").trim()
            if (!isValidReleaseTag(tag)) return FetchOutcome.Failure(AppUpdateFailure.INVALID_RESPONSE)
            val url = json.optString("html_url").trim()
            val trustedVersion = trustedReleaseVersion(url, source)
                ?: return FetchOutcome.Failure(AppUpdateFailure.UNTRUSTED_SOURCE)
            val version = tag.removePrefix("v")
            // 标签与发行链接必须指向同一个版本，否则响应自相矛盾。
            if (trustedVersion != version) return FetchOutcome.Failure(AppUpdateFailure.INVALID_RESPONSE)
            return FetchOutcome.Success(AppLatestRelease(version = version, url = url))
        }
    }

    /**
     * 网页回退：只跟随同仓库的可信跳转，最终版本取自落点的正式发行标签地址。
     */
    private fun fetchLatestFromReleasePage(
        client: OkHttpClient,
        source: AppUpdateSource,
        deadlineNanos: Long,
    ): FetchOutcome {
        var target = parseHttpUrl(source.webLatestUrl)
            ?: return FetchOutcome.Failure(AppUpdateFailure.UNTRUSTED_SOURCE)
        if (!isTrustedRepositoryLocation(target, source)) {
            return FetchOutcome.Failure(AppUpdateFailure.UNTRUSTED_SOURCE)
        }
        var redirects = 0
        while (true) {
            val request = Request.Builder()
                .url(target)
                .header("Accept", "text/html")
                .header("User-Agent", USER_AGENT)
                .build()
            val response = execute(client, request, deadlineNanos)
                ?: return FetchOutcome.Failure(AppUpdateFailure.NETWORK)
            response.use { page ->
                when {
                    page.isRedirect -> {
                        if (redirects >= MAX_REDIRECTS) {
                            return FetchOutcome.Failure(AppUpdateFailure.UNTRUSTED_SOURCE)
                        }
                        val location = page.header("Location")
                            ?.let { page.request.url.resolve(it) }
                            ?: return FetchOutcome.Failure(AppUpdateFailure.UNTRUSTED_SOURCE)
                        if (!isTrustedRepositoryLocation(location, source)) {
                            return FetchOutcome.Failure(AppUpdateFailure.UNTRUSTED_SOURCE)
                        }
                        target = location
                        redirects++
                    }

                    page.isSuccessful -> {
                        val version = trustedReleaseVersion(page.request.url, source)
                            ?: return FetchOutcome.Failure(AppUpdateFailure.UNTRUSTED_SOURCE)
                        return FetchOutcome.Success(
                            AppLatestRelease(version = version, url = page.request.url.toString()),
                        )
                    }

                    else -> return failureFromResponse(page, bodyText(page))
                }
            }
        }
    }

    private fun failureFromResponse(response: Response, body: String): FetchOutcome.Failure {
        val code = response.code
        val rateLimited = code == 429 || (code == 403 && hasRateLimitEvidence(response, body))
        return if (rateLimited) {
            FetchOutcome.Failure(
                failure = AppUpdateFailure.RATE_LIMITED,
                httpCode = code,
                resetAtMillis = rateLimitResetAtMillis(response),
            )
        } else {
            FetchOutcome.Failure(failure = AppUpdateFailure.HTTP_ERROR, httpCode = code)
        }
    }

    /** 剩余配额为 0、带 Retry-After，或 GitHub 明确告知限流，才算限流证据；普通 403 不算。 */
    private fun hasRateLimitEvidence(response: Response, body: String): Boolean {
        if (response.header("Retry-After") != null) return true
        if (response.header("X-RateLimit-Remaining")?.trim() == "0") return true
        return body.contains("rate limit", ignoreCase = true)
    }

    /** 重置时间按当前响应动态换算，历史配额恢复时间不写死。 */
    private fun rateLimitResetAtMillis(response: Response): Long? {
        val now = System.currentTimeMillis()
        response.header("X-RateLimit-Reset")?.trim()?.toLongOrNull()?.let { epochSeconds ->
            val millis = TimeUnit.SECONDS.toMillis(epochSeconds)
            return millis.takeIf { it > now }
        }
        response.header("Retry-After")?.trim()?.toLongOrNull()?.let { seconds ->
            if (seconds > 0) return now + TimeUnit.SECONDS.toMillis(seconds)
        }
        return null
    }

    private fun execute(client: OkHttpClient, request: Request, deadlineNanos: Long): Response? {
        if (System.nanoTime() - deadlineNanos > 0) return null
        return runCatching { client.newCall(request).execute() }.getOrNull()
    }

    private fun bodyText(response: Response): String =
        runCatching { response.body.string() }.getOrNull().orEmpty()

    private fun parseHttpUrl(url: String): HttpUrl? =
        runCatching { Request.Builder().url(url).build().url }.getOrNull()

    private fun isTrustedOrigin(url: HttpUrl, source: AppUpdateSource): Boolean {
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        if (!url.host.equals(source.trustedHost, ignoreCase = true)) return false
        if (source.httpsOnly && (!url.isHttps || url.port != HTTPS_PORT)) return false
        return true
    }

    private fun isTrustedRepositoryLocation(url: HttpUrl, source: AppUpdateSource): Boolean {
        if (!isTrustedOrigin(url, source)) return false
        val repositoryPath = source.repositoryPath.trimEnd('/')
        return url.encodedPath == repositoryPath || url.encodedPath.startsWith("$repositoryPath/")
    }

    private fun trustedReleaseVersion(url: HttpUrl, source: AppUpdateSource): String? {
        if (!isTrustedRepositoryLocation(url, source)) return null
        if (url.query != null || url.fragment != null) return null
        val prefix = "${source.repositoryPath.trimEnd('/')}/releases/tag/"
        if (!url.encodedPath.startsWith(prefix)) return null
        val tag = url.encodedPath.removePrefix(prefix)
        if (!isValidReleaseTag(tag)) return null
        return tag.removePrefix("v")
    }

    private fun isValidReleaseTag(tag: String): Boolean = RELEASE_TAG_PATTERN.matches(tag)

    private sealed interface FetchOutcome {
        data class Success(val release: AppLatestRelease) : FetchOutcome
        data class Failure(
            val failure: AppUpdateFailure,
            val httpCode: Int? = null,
            val resetAtMillis: Long? = null,
        ) : FetchOutcome
    }

    // 发版标签带 v 前缀，例如 v4.0.3。
    private val RELEASE_TAG_PATTERN = Regex("^v\\d+(\\.\\d+)*$")

    private val checkInFlight = AtomicBoolean(false)

    private const val HTTPS_PORT = 443
    private const val MAX_REDIRECTS = 5
    private const val CHECK_TIMEOUT_MILLIS = 20_000L
    private const val USER_AGENT = "Eta-Update-Checker"

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
}
