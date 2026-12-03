package com.fish.charging.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/** 更新流程当前走到哪一步。同一时间只跑一条。 */
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val version: String) : UpdateState
    data class Available(val release: ReleaseInfo) : UpdateState

    data class Downloading(
        val release: ReleaseInfo,
        val downloaded: Long,
        /** 服务端没给长度时为 0。 */
        val total: Long,
        /** 当前走的是哪个源，慢网时方便看清。 */
        val source: String = "",
    ) : UpdateState {
        val fraction: Float?
            get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else null
    }

    data class Downloaded(val release: ReleaseInfo, val file: File) : UpdateState

    /** 需要"安装未知应用"授权；[file] 留着，用户从设置回来可以直接续上。 */
    data class NeedsPermission(val release: ReleaseInfo, val file: File) : UpdateState

    /** [release] 非空表示可以重试下载。 */
    data class Failed(val message: String, val release: ReleaseInfo? = null) : UpdateState
}

/**
 * 驱动「检查 → 下载 → 交给系统安装器」这条流程。
 *
 * 作用域挂在 Activity 上而不是某个 Composable：下载要在弹窗关掉之后继续跑，
 * 用户回来时进度还在原地。
 *
 * 与 NetMusic / LumaGA 的差异：这里**不做多源并发测速**。
 * 包只有 4 MB 出头，测速本身要花的时间就快赶上直接下完了；
 * 按顺序试、失败换源、官方直连兜底已经够用，代码也少一半。
 */
class UpdateModel private constructor(private val context: Context) {

    /**
     * 自己持有作用域，不跟着界面走。
     *
     * 之前挂在 Composable 的 rememberCoroutineScope 上，用户从设置页切到底栏
     * 「功率」，页面一销毁下载就被取消了 —— 而 4 MB 的包恰恰要下十几秒，
     * 正好覆盖"边下边切走"这个最常见的操作。
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    private var job: Job? = null

    private val downloadDir: File get() = File(context.cacheDir, "updates")

    val isBusy: Boolean
        get() = _state.value is UpdateState.Checking || _state.value is UpdateState.Downloading

    fun reset() {
        job?.cancel()
        job = null
        _state.value = UpdateState.Idle
    }

    /** 系统是否允许本应用发起安装。 */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun check() {
        if (isBusy) return
        _state.value = UpdateState.Checking
        job = scope.launch {
            AppUpdate.fetchLatestRelease()
                .onSuccess { release ->
                    if (AppUpdate.isNewer(release.version)) {
                        _state.value = UpdateState.Available(release)
                    } else {
                        // 缓存里那份就是当前版本了，留着只占空间
                        withContext(Dispatchers.IO) {
                            downloadDir.listFiles()?.forEach { it.delete() }
                        }
                        _state.value = UpdateState.UpToDate(AppUpdate.currentVersion)
                    }
                }
                .onFailure { _state.value = UpdateState.Failed(it.readable()) }
        }
    }

    fun download(release: ReleaseInfo) {
        if (isBusy) return
        val url = release.apkUrl
        if (url == null) {
            _state.value = UpdateState.Failed("这个版本没有附带 APK", release)
            return
        }
        _state.value = UpdateState.Downloading(release, 0, release.apkSize)
        job = scope.launch {
            runCatching { downloadApk(url, release) }
                .onSuccess { _state.value = UpdateState.Downloaded(release, it) }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    _state.value = UpdateState.Failed(error.readable(), release)
                }
        }
    }

    /** 唤起系统安装器；没有安装权限时先引导去授权。 */
    fun install(release: ReleaseInfo, file: File) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            _state.value = UpdateState.NeedsPermission(release, file)
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK,
                )
            }
            context.startActivity(intent)
        }.onFailure { _state.value = UpdateState.Failed(it.readable(), release) }
    }

    fun openInstallPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    /**
     * 按顺序试每个源，写 `.part` 续传。
     *
     * 一个源失败（非 2xx / 连接断 / 写盘异常）就换下一个，
     * 已下载的字节留在文件里，下一个源带 Range 接着下 —— 换源不必从头来。
     */
    private suspend fun downloadApk(url: String, release: ReleaseInfo): File =
        withContext(Dispatchers.IO) {
            downloadDir.mkdirs()
            val target = File(downloadDir, "ChargingPower-${release.version}.apk")
            val partial = File(target.path + ".part")
            val expected = release.apkSize

            // 上次已经下完整，直接收尾
            if (isComplete(partial, expected)) {
                if (target.exists()) target.delete()
                partial.renameTo(target)
                return@withContext target
            }

            var existing = if (partial.exists()) partial.length() else 0L
            if (expected > 0 && existing > expected) {
                partial.delete()
                existing = 0L
            }

            var lastError = "没有可用的下载源"
            for (source in AppUpdate.downloadSources(url)) {
                existing = if (partial.exists()) partial.length() else 0L
                _state.value = UpdateState.Downloading(release, existing, expected, source.label)

                when (val result = trySource(source, partial, existing, expected, release)) {
                    is SourceResult.Done -> {
                        if (!isComplete(partial, expected)) {
                            lastError = "下载不完整（${partial.length()} / $expected 字节）"
                            continue
                        }
                        downloadDir.listFiles()?.forEach { f ->
                            if (f != partial) runCatching { f.delete() }
                        }
                        if (target.exists()) target.delete()
                        if (!partial.renameTo(target)) {
                            partial.copyTo(target, overwrite = true)
                            partial.delete()
                        }
                        return@withContext target
                    }
                    is SourceResult.Switch -> lastError = result.reason
                }
            }
            throw IOException(lastError)
        }

    private sealed interface SourceResult {
        data object Done : SourceResult
        data class Switch(val reason: String) : SourceResult
    }

    private suspend fun trySource(
        source: AppUpdate.DownloadSource,
        partial: File,
        startAt: Long,
        expected: Long,
        release: ReleaseInfo,
    ): SourceResult = withContext(Dispatchers.IO) {
        val connection: HttpURLConnection
        try {
            connection = (URL(source.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ChargingPower/${release.version}")
                if (startAt > 0) setRequestProperty("Range", "bytes=$startAt-")
            }
        } catch (e: Exception) {
            return@withContext SourceResult.Switch("连接失败：${e.javaClass.simpleName}")
        }

        try {
            val code = connection.responseCode
            if (code !in 200..299) return@withContext SourceResult.Switch("HTTP $code")

            val append = code == 206 && startAt > 0
            val remaining = connection.contentLengthLong
            val total = when {
                expected > 0 -> expected
                append && remaining > 0 -> startAt + remaining
                else -> remaining
            }

            var written = if (append) startAt else 0L
            var lastReported = written

            val raf = RandomAccessFile(partial, "rw")
            try {
                if (append) raf.seek(startAt) else raf.setLength(0L)
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        raf.write(buffer, 0, read)
                        written += read
                        // 每 256 KB 更新一次进度，避免频繁重组
                        if (written - lastReported >= PROGRESS_STEP_BYTES) {
                            lastReported = written
                            _state.value = UpdateState.Downloading(
                                release, written, total, source.label,
                            )
                        }
                    }
                }
            } finally {
                raf.close()
            }

            if (total > 0 && written < total) {
                return@withContext SourceResult.Switch("连接中断（$written / $total）")
            }
            SourceResult.Done
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: IOException) {
            SourceResult.Switch("网络中断：${e.message ?: "IO 异常"}")
        } finally {
            connection.disconnect()
        }
    }

    private fun isComplete(file: File, expected: Long): Boolean =
        file.exists() && file.length() > 0 && (expected <= 0 || file.length() == expected)

    /**
     * 把异常翻译成用户能看懂的一句话。
     *
     * `Permission denied` 在 Java 里是句万能话，但这条链路上只有一种可能：
     * 清单里少了 `INTERNET`。不点破的话，用户会以为是网络差，
     * 反复点重试也没用。
     */
    private fun Throwable.readable(): String {
        val raw = message?.takeIf { it.isNotBlank() } ?: this::class.java.simpleName
        return when {
            raw.contains("Permission denied", ignoreCase = true) ->
                "当前安装包缺少网络权限（INTERNET），点重试也不会好。需要手动安装一次带网络权限的新版本。"
            raw.contains("Unable to resolve host", ignoreCase = true) ||
                raw.contains("UnknownHost", ignoreCase = true) ->
                "域名解析失败：当前网络连不上 GitHub，换个网络或直接去 Releases 页面下载。"
            else -> raw
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val PROGRESS_STEP_BYTES = 256L * 1024

        @Volatile
        private var instance: UpdateModel? = null

        fun get(context: Context): UpdateModel =
            instance ?: synchronized(this) {
                instance ?: UpdateModel(context.applicationContext).also { instance = it }
            }
    }
}
