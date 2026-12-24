package moe.chenxy.fiilpods.f048

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class ModelDownloadState(
    val activeModel: SherpaAsrModel? = null,
    val phase: String = "",
    val progress: Float = 0f,
    val downloadedMb: Float = 0f,
    val totalMb: Float = 0f,
    val error: String = "",
)

/**
 * App 内置 Sherpa-ONNX 离线流式语音识别模型管理器：
 * - 支持一键下载（优先直连 GitHub Release，失败自动回退国内镜像）
 * - 支持断点覆盖、取消下载、流式解压 .tar.bz2 仅提取所需 4 个文件、以及一键删除释放空间
 */
object SherpaModelManager {

    private const val INT8_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-2026-06-05-int8.tar.bz2"
    private const val FP32_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-2026-06-05.tar.bz2"

    private val MIRROR_PREFIXES = listOf(
        "", // 优先直连
        "https://gh-proxy.com/",
        "https://mirror.ghproxy.com/",
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _downloadState = MutableStateFlow(ModelDownloadState())
    val downloadState: StateFlow<ModelDownloadState> = _downloadState.asStateFlow()

    @Volatile
    private var currentJob: Job? = null

    fun modelUrl(model: SherpaAsrModel): String = when (model) {
        SherpaAsrModel.X_ASR_INT8 -> INT8_URL
        SherpaAsrModel.X_ASR_FP32 -> FP32_URL
    }

    fun startDownload(context: Context, model: SherpaAsrModel) {
        if (currentJob?.isActive == true) return
        val appCtx = context.applicationContext
        currentJob = scope.launch {
            val baseDir = appCtx.getExternalFilesDir(null) ?: appCtx.filesDir
            val targetDir = File(baseDir, model.folderRel)
            val tmpArchive = File(appCtx.cacheDir, "sherpa_${model.id}.tar.bz2")
            val tmpExtractDir = File(appCtx.cacheDir, "sherpa_extract_${model.id}")
            try {
                _downloadState.value = ModelDownloadState(
                    activeModel = model,
                    phase = "正在连接模型源…",
                    progress = 0f,
                )

                val rawUrl = modelUrl(model)
                var downloaded = false
                var lastErr: Exception? = null

                for ((idx, prefix) in MIRROR_PREFIXES.withIndex()) {
                    val tryUrl = if (prefix.isEmpty()) rawUrl else "$prefix$rawUrl"
                    val label = if (prefix.isEmpty()) "GitHub 官方源" else "加速镜像 #$idx"
                    try {
                        _downloadState.value = _downloadState.value.copy(
                            phase = "正在从 $label 下载 ${model.label}…",
                            error = "",
                        )
                        val req = Request.Builder().url(tryUrl).build()
                        httpClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                throw RuntimeException("HTTP ${resp.code}")
                            }
                            val body = resp.body ?: throw RuntimeException("空响应体")
                            val totalBytes = body.contentLength().coerceAtLeast(1L)
                            val totalMb = totalBytes / (1024f * 1024f)
                            tmpArchive.parentFile?.mkdirs()
                            body.byteStream().use { input ->
                                FileOutputStream(tmpArchive).use { out ->
                                    val buf = ByteArray(64 * 1024)
                                    var sum = 0L
                                    var lastEmit = 0L
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n <= 0) break
                                        out.write(buf, 0, n)
                                        sum += n
                                        val now = System.currentTimeMillis()
                                        if (now - lastEmit >= 250L) {
                                            lastEmit = now
                                            _downloadState.value = _downloadState.value.copy(
                                                phase = "下载中 ($label)…",
                                                progress = (sum.toFloat() / totalBytes).coerceIn(0f, 0.9f),
                                                downloadedMb = sum / (1024f * 1024f),
                                                totalMb = totalMb,
                                            )
                                        }
                                    }
                                }
                            }
                            downloaded = true
                        }
                        if (downloaded) break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastErr = e
                        tmpArchive.delete()
                    }
                }

                if (!downloaded) {
                    throw RuntimeException("下载失败（已尝试官方源与镜像）：${lastErr?.message}")
                }

                _downloadState.value = _downloadState.value.copy(
                    phase = "下载完成，正在解压模型文件…",
                    progress = 0.92f,
                )

                val neededFiles = setOf(
                    model.encoderFile,
                    model.decoderFile,
                    model.joinerFile,
                    "tokens.txt",
                )
                tmpExtractDir.deleteRecursively()
                tmpExtractDir.mkdirs()

                var extractedCount = 0
                FileInputStream(tmpArchive).use { fis ->
                    BufferedInputStream(fis, 64 * 1024).use { bis ->
                        BZip2CompressorInputStream(bis, true).use { bzis ->
                            TarArchiveInputStream(bzis).use { tar ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val entry = tar.nextEntry ?: break
                                    if (entry.isDirectory) continue
                                    val baseName = File(entry.name).name
                                    if (baseName in neededFiles) {
                                        val outFile = File(tmpExtractDir, baseName)
                                        FileOutputStream(outFile).use { fos ->
                                            while (true) {
                                                val n = tar.read(buf)
                                                if (n <= 0) break
                                                fos.write(buf, 0, n)
                                            }
                                        }
                                        extractedCount++
                                    }
                                }
                            }
                        }
                    }
                }

                if (extractedCount < neededFiles.size) {
                    throw RuntimeException("解压不完整（仅找到 $extractedCount/${neededFiles.size} 个模型文件）")
                }

                targetDir.mkdirs()
                neededFiles.forEach { name ->
                    val src = File(tmpExtractDir, name)
                    val dst = File(targetDir, name)
                    if (dst.exists()) dst.delete()
                    if (!src.renameTo(dst)) {
                        src.copyTo(dst, overwrite = true)
                        src.delete()
                    }
                }

                tmpArchive.delete()
                tmpExtractDir.deleteRecursively()

                SimultaneousInterpreter.refreshLocalAsrModels(appCtx)
                SimultaneousInterpreter.selectAsrModel(model)

                _downloadState.value = ModelDownloadState(
                    activeModel = null,
                    phase = "✓ ${model.label} 已安装并切换就绪",
                    progress = 1f,
                )
            } catch (e: CancellationException) {
                tmpArchive.delete()
                tmpExtractDir.deleteRecursively()
                _downloadState.value = ModelDownloadState(phase = "已取消下载")
            } catch (e: Exception) {
                tmpArchive.delete()
                tmpExtractDir.deleteRecursively()
                _downloadState.value = ModelDownloadState(
                    activeModel = null,
                    phase = "",
                    error = e.message ?: "模型下载或解压失败",
                )
            }
        }
    }

    fun cancelDownload() {
        currentJob?.cancel()
        currentJob = null
    }

    fun deleteModel(context: Context, model: SherpaAsrModel) {
        val appCtx = context.applicationContext
        val baseDir = appCtx.getExternalFilesDir(null) ?: appCtx.filesDir
        val targetDir = File(baseDir, model.folderRel)
        if (targetDir.exists()) {
            targetDir.deleteRecursively()
        }
        SimultaneousInterpreter.refreshLocalAsrModels(appCtx)
    }
}
