package com.fish.charging.update

import com.fish.charging.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** 一次 GitHub Release，只保留更新流程需要的那几个字段。 */
data class ReleaseInfo(
    /** 去掉 `v` 前缀的版本号，例如 `1.9`。 */
    val version: String,
    val tagName: String,
    val title: String,
    /** Release 正文（markdown），直接当纯文本展示。 */
    val notes: String,
    val pageUrl: String,
    /** APK 资产地址；某些 release 可能没传包，此时为 null。 */
    val apkUrl: String?,
    val apkSize: Long,
)

/**
 * 更新检查，对着本仓库的 `releases/latest` 走。
 *
 * 实现刻意只用 `HttpURLConnection` + `org.json`：
 * 这个 App 没有引入任何 HTTP 客户端（连 OkHttp 都没有），
 * 为了一次版本检查塞一个网络库进来不划算，也让包体白白变大。
 *
 * 这套结构参考 NetMusic（Mei）的 UpdateRepository，并沿用本机
 * LumaGA 工程里已经验证过的版本比较与换源策略。
 */
object AppUpdate {

    /** 仓库坐标。改仓名只改这两行。 */
    private const val OWNER = "ZHAOSHANHE33"
    private const val REPO = "ChargingLive"

    private const val LATEST_API = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
    private const val RELEASES_URL = "https://github.com/$OWNER/$REPO/releases"

    private const val TIMEOUT_MS = 15_000

    /** 当前运行的版本，例如 `1.8`。 */
    val currentVersion: String get() = BuildConfig.VERSION_NAME

    val releasesPage: String get() = RELEASES_URL

    suspend fun fetchLatestRelease(): Result<ReleaseInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val connection = (URL(LATEST_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                // GitHub 拒绝没有 User-Agent 的请求，返回 403
                setRequestProperty("User-Agent", "${USER_AGENT}/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            try {
                val code = connection.responseCode
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                parseRelease(JSONObject(body))
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun parseRelease(json: JSONObject): ReleaseInfo {
        val tag = json.optString("tag_name").ifBlank { throw IllegalStateException("no tag_name") }

        var apkUrl: String? = null
        var apkSize = 0L
        val assets = json.optJSONArray("assets")
        for (i in 0 until (assets?.length() ?: 0)) {
            val asset = assets?.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            apkUrl = asset.optString("browser_download_url").takeIf { it.isNotBlank() } ?: continue
            apkSize = asset.optLong("size")
            break
        }

        return ReleaseInfo(
            version = normalize(tag),
            tagName = tag,
            title = json.optString("name").ifBlank { tag },
            notes = json.optString("body").trim(),
            pageUrl = json.optString("html_url").ifBlank { RELEASES_URL },
            apkUrl = apkUrl,
            apkSize = apkSize,
        )
    }

    fun isNewer(latest: String, current: String = currentVersion): Boolean =
        compareVersions(latest, current) > 0

    /**
     * 按点分段做数值比较，容忍 `v` 前缀和缺省段（`1.8` 等于 `1.8.0`）。
     * 数字段之后的内容一律忽略，所以 `1.8.0-beta` 与 `1.8.0` 同级
     * —— `releases/latest` 本来就不返回预发布版本。
     */
    fun compareVersions(lhs: String, rhs: String): Int {
        val left = components(lhs)
        val right = components(rhs)
        for (i in 0 until maxOf(left.size, right.size)) {
            val a = left.getOrElse(i) { 0 }
            val b = right.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    private fun normalize(raw: String): String = raw.trim().removePrefix("v").removePrefix("V")

    private fun components(raw: String): List<Int> =
        normalize(raw)
            .takeWhile { it.isDigit() || it == '.' }
            .split('.')
            .mapNotNull { it.toIntOrNull() }

    /** 一个下载端点：公共加速反代，或者官方直连（兜底）。 */
    data class DownloadSource(val label: String, val url: String)

    /**
     * 把 Release 的 APK 地址展开成「若干加速镜像 + 官方直连」。
     *
     * 国内直连 GitHub Release 经常只有十几 KB/s，所以前面挂几个公共反代；
     * 这些是社区服务，随时可能失效，所以下载层按顺序试、失败自动换下一个，
     * 官方直连永远留在最后兜底。
     */
    fun downloadSources(apkUrl: String): List<DownloadSource> {
        if (apkUrl.isBlank()) return emptyList()
        return MIRRORS.map { (label, prefix) -> DownloadSource(label, prefix + apkUrl) } +
            DownloadSource("GitHub 直连", apkUrl)
    }

    private val MIRRORS = listOf(
        "ghfast.top" to "https://ghfast.top/",
        "ghproxy.net" to "https://ghproxy.net/",
        "gh-proxy.com" to "https://gh-proxy.com/",
        "moeyy.xyz" to "https://github.moeyy.xyz/",
    )

    private const val USER_AGENT = "ChargingPower"
}
