package moe.chenxy.fiilpods.f048

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/**
 * 多模型录音转写与会议摘要客户端（零额外依赖，基于标准 HttpURLConnection）。
 *
 * 支持：
 * - `gemini`：Google Gemini 原生音频多模态（<=18MB 内联 Base64，>18MB Files API 分片上传）
 * - `openai_audio`：OpenAI 兼容单步多模态音频直传（chat/completions + input_audio）
 * - `openai_whisper`：OpenAI 兼容两步模式（audio/transcriptions + chat/completions）
 */
object AiTranscribeClient {

    const val PROVIDER_GEMINI = "gemini"
    const val PROVIDER_QWEN = "qwen"
    const val PROVIDER_DOUBAO = "doubao"
    const val PROVIDER_OPENAI_AUDIO = "openai_audio"
    const val PROVIDER_OPENAI_WHISPER = "openai_whisper"

    private const val PREFS = "f048_ai_config"
    private const val GEMINI_INLINE_LIMIT = 18 * 1024 * 1024
    private const val QWEN_AUDIO_LIMIT = 10 * 1024 * 1024

    val PROVIDER_LABELS = linkedMapOf(
        PROVIDER_GEMINI to "Google Gemini（原生音频）",
        PROVIDER_QWEN to "阿里云通义千问 Qwen（国内直连）",
        PROVIDER_DOUBAO to "火山引擎豆包 Doubao（国内直连）",
        PROVIDER_OPENAI_AUDIO to "OpenAI 兼容（多模态直传）",
        PROVIDER_OPENAI_WHISPER to "OpenAI 兼容（Whisper + LLM）",
    )

    const val DEFAULT_PROMPT =
        "请仔细聆听这段录音，并按以下 Markdown 结构输出中文结果：\n" +
            "1. **核心摘要**：3~5 条要点概括核心内容。\n" +
            "2. **待办与结论**：如有明确行动项或结论请列出；没有则写「无」。\n" +
            "3. **带时间戳逐字稿**：按说话人与大致时间戳（[MM:SS]）整理完整内容。"

    data class Config(
        val provider: String = PROVIDER_GEMINI,
        val geminiApiKey: String = "",
        val geminiBaseUrl: String = "https://generativelanguage.googleapis.com",
        val geminiModel: String = "gemini-2.5-flash",
        val qwenApiKey: String = "",
        val qwenBaseUrl: String = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        val qwenModel: String = "qwen-omni-turbo",
        val doubaoApiKey: String = "",
        val doubaoBaseUrl: String = "https://ark.cn-beijing.volces.com/api/v3",
        val doubaoModel: String = "doubao-1-5-pro-32k-250115",
        val openaiApiKey: String = "",
        val openaiBaseUrl: String = "https://api.openai.com/v1",
        val openaiModel: String = "gpt-4o-audio-preview",
        val whisperApiKey: String = "",
        val whisperBaseUrl: String = "https://api.openai.com/v1",
        val whisperAsrModel: String = "whisper-1",
        val whisperLlmModel: String = "gpt-4o-mini",
        val whisperLlmBaseUrl: String = "",
        val whisperLlmApiKey: String = "",
        val proxyUrl: String = "",
        val prompt: String = DEFAULT_PROMPT,
    )

    fun loadConfig(context: Context): Config {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Config(
            provider = sp.getString("provider", PROVIDER_GEMINI) ?: PROVIDER_GEMINI,
            geminiApiKey = sp.getString("geminiApiKey", "") ?: "",
            geminiBaseUrl = sp.getString("geminiBaseUrl", "https://generativelanguage.googleapis.com")
                ?: "https://generativelanguage.googleapis.com",
            geminiModel = sp.getString("geminiModel", "gemini-2.5-flash") ?: "gemini-2.5-flash",
            qwenApiKey = sp.getString("qwenApiKey", "") ?: "",
            qwenBaseUrl = sp.getString("qwenBaseUrl", "https://dashscope.aliyuncs.com/compatible-mode/v1")
                ?: "https://dashscope.aliyuncs.com/compatible-mode/v1",
            qwenModel = sp.getString("qwenModel", "qwen-omni-turbo") ?: "qwen-omni-turbo",
            doubaoApiKey = sp.getString("doubaoApiKey", "") ?: "",
            doubaoBaseUrl = sp.getString("doubaoBaseUrl", "https://ark.cn-beijing.volces.com/api/v3")
                ?: "https://ark.cn-beijing.volces.com/api/v3",
            doubaoModel = sp.getString("doubaoModel", "doubao-1-5-pro-32k-250115") ?: "doubao-1-5-pro-32k-250115",
            openaiApiKey = sp.getString("openaiApiKey", "") ?: "",
            openaiBaseUrl = sp.getString("openaiBaseUrl", "https://api.openai.com/v1")
                ?: "https://api.openai.com/v1",
            openaiModel = sp.getString("openaiModel", "gpt-4o-audio-preview") ?: "gpt-4o-audio-preview",
            whisperApiKey = sp.getString("whisperApiKey", "") ?: "",
            whisperBaseUrl = sp.getString("whisperBaseUrl", "https://api.openai.com/v1")
                ?: "https://api.openai.com/v1",
            whisperAsrModel = sp.getString("whisperAsrModel", "whisper-1") ?: "whisper-1",
            whisperLlmModel = sp.getString("whisperLlmModel", "gpt-4o-mini") ?: "gpt-4o-mini",
            whisperLlmBaseUrl = sp.getString("whisperLlmBaseUrl", "") ?: "",
            whisperLlmApiKey = sp.getString("whisperLlmApiKey", "") ?: "",
            proxyUrl = sp.getString("proxyUrl", "") ?: "",
            prompt = sp.getString("prompt", DEFAULT_PROMPT) ?: DEFAULT_PROMPT,
        )
    }

    fun saveConfig(context: Context, cfg: Config) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("provider", cfg.provider)
            .putString("geminiApiKey", cfg.geminiApiKey)
            .putString("geminiBaseUrl", cfg.geminiBaseUrl)
            .putString("geminiModel", cfg.geminiModel)
            .putString("qwenApiKey", cfg.qwenApiKey)
            .putString("qwenBaseUrl", cfg.qwenBaseUrl)
            .putString("qwenModel", cfg.qwenModel)
            .putString("doubaoApiKey", cfg.doubaoApiKey)
            .putString("doubaoBaseUrl", cfg.doubaoBaseUrl)
            .putString("doubaoModel", cfg.doubaoModel)
            .putString("openaiApiKey", cfg.openaiApiKey)
            .putString("openaiBaseUrl", cfg.openaiBaseUrl)
            .putString("openaiModel", cfg.openaiModel)
            .putString("whisperApiKey", cfg.whisperApiKey)
            .putString("whisperBaseUrl", cfg.whisperBaseUrl)
            .putString("whisperAsrModel", cfg.whisperAsrModel)
            .putString("whisperLlmModel", cfg.whisperLlmModel)
            .putString("whisperLlmBaseUrl", cfg.whisperLlmBaseUrl)
            .putString("whisperLlmApiKey", cfg.whisperLlmApiKey)
            .putString("proxyUrl", cfg.proxyUrl)
            .putString("prompt", cfg.prompt)
            .apply()
    }

    private fun openConn(urlStr: String, proxyUrl: String): HttpURLConnection {
        val url = URL(urlStr)
        val p = proxyUrl.trim()
        val conn = if (p.isNotEmpty()) {
            val uri = URI(if (p.contains("://")) p else "http://$p")
            val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(uri.host, if (uri.port > 0) uri.port else 7890))
            url.openConnection(proxy) as HttpURLConnection
        } else {
            url.openConnection() as HttpURLConnection
        }
        conn.connectTimeout = 30_000
        conn.readTimeout = 180_000
        return conn
    }

    private fun httpRequest(
        urlStr: String,
        method: String = "POST",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        proxyUrl: String = "",
    ): Pair<Map<String, String>, String> {
        val conn = openConn(urlStr, proxyUrl)
        conn.requestMethod = method
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        if (body != null) {
            conn.doOutput = true
            conn.outputStream.use { it.write(body) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        val respHeaders = LinkedHashMap<String, String>()
        conn.headerFields?.forEach { (k, v) ->
            if (k != null && !v.isNullOrEmpty()) respHeaders[k.lowercase()] = v[0]
        }
        conn.disconnect()
        if (code !in 200..299) {
            throw RuntimeException("HTTP $code 请求失败：${text.take(400)}")
        }
        return respHeaders to text
    }

    private fun guessMimeAndFmt(file: File): Pair<String, String> = when (file.extension.lowercase()) {
        "ogg", "opus" -> "audio/ogg" to "ogg"
        "wav" -> "audio/wav" to "wav"
        "mp3" -> "audio/mpeg" to "mp3"
        "m4a" -> "audio/mp4" to "m4a"
        else -> "audio/ogg" to "ogg"
    }

    fun transcribeAndSummarize(
        audioFile: File,
        cfg: Config,
        onProgress: (String) -> Unit,
    ): String = transcribeAndSummarize(audioFile, cfg, onProgress, null)

    fun transcribeAndSummarize(
        audioFile: File,
        cfg: Config,
        onProgress: (String) -> Unit,
        context: Context?,
    ): String {
        if (!audioFile.exists()) throw IllegalArgumentException("录音文件不存在：${audioFile.name}")
        return when (cfg.provider) {
            PROVIDER_GEMINI -> runGemini(audioFile, cfg, onProgress)
            PROVIDER_QWEN -> runQwen(context, audioFile, cfg, onProgress)
            PROVIDER_DOUBAO -> runDoubao(context, audioFile, cfg, onProgress)
            PROVIDER_OPENAI_AUDIO -> runOpenAiAudio(audioFile, cfg, onProgress)
            PROVIDER_OPENAI_WHISPER -> runOpenAiWhisper(audioFile, cfg, onProgress)
            else -> throw IllegalArgumentException("不支持的模型引擎：${cfg.provider}")
        }
    }

    private fun runQwen(context: Context?, file: File, cfg: Config, onProgress: (String) -> Unit): String {
        val key = cfg.qwenApiKey.trim()
        if (key.isEmpty()) throw IllegalStateException("请先配置阿里云百炼 Qwen API Key")
        val base = cfg.qwenBaseUrl.trim().trimEnd('/').ifEmpty { "https://dashscope.aliyuncs.com/compatible-mode/v1" }
        val model = cfg.qwenModel.trim().ifEmpty { "qwen-omni-turbo" }
        val (mime, fmt) = guessMimeAndFmt(file)
        val raw = file.readBytes()

        val isAudioCapableModel = model.contains("omni", ignoreCase = true) || model.contains("audio", ignoreCase = true)
        val directSupportedFmt = fmt == "wav" || fmt == "mp3"

        if (isAudioCapableModel && directSupportedFmt && raw.size <= QWEN_AUDIO_LIMIT) {
            try {
                onProgress("正在调用阿里云 $model 原生解析音频 (${raw.size / 1024} KB)…")
                val dataUrl = "data:$mime;base64,${Base64.encodeToString(raw, Base64.NO_WRAP)}"
                val body = JSONObject()
                    .put("model", model)
                    .put("modalities", JSONArray().put("text"))
                    .put(
                        "messages",
                        JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put(
                                    "content",
                                    JSONArray()
                                        .put(
                                            JSONObject()
                                                .put("type", "input_audio")
                                                .put(
                                                    "input_audio",
                                                    JSONObject()
                                                        .put("data", dataUrl)
                                                        .put("format", fmt),
                                                ),
                                        )
                                        .put(JSONObject().put("type", "text").put("text", cfg.prompt.ifBlank { DEFAULT_PROMPT })),
                                ),
                        ),
                    ).toString().toByteArray(Charsets.UTF_8)

                val (_, resp) = httpRequest(
                    "$base/chat/completions",
                    headers = mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json"),
                    body = body,
                    proxyUrl = cfg.proxyUrl,
                )
                return parseOpenAiChat(resp)
            } catch (e: Exception) {
                if (context == null) throw e
                onProgress("原生音频直传受限，自动切换为「本地 Sherpa 离线转写 + Qwen 总结」…")
            }
        }

        val ctx = context ?: throw IllegalStateException("当前音频格式/模型需要本机 Sherpa 离线转写支持")
        val transcript = transcribeAudioLocally(ctx, file, onProgress)
        val summary = summarizeTranscriptText(transcript, cfg, onProgress)
        return "$summary\n\n---\n\n### 本地离线转写原稿 (Sherpa-ONNX)\n\n$transcript"
    }

    private fun runDoubao(context: Context?, file: File, cfg: Config, onProgress: (String) -> Unit): String {
        val key = cfg.doubaoApiKey.trim()
        if (key.isEmpty()) throw IllegalStateException("请先配置火山引擎豆包 API Key")
        val ctx = context ?: throw IllegalStateException("豆包总结音频需要本机 Sherpa 离线转写支持")
        val transcript = transcribeAudioLocally(ctx, file, onProgress)
        val summary = summarizeTranscriptText(transcript, cfg, onProgress)
        return "$summary\n\n---\n\n### 本地离线转写原稿 (Sherpa-ONNX)\n\n$transcript"
    }

    /**
     * 使用本机已安装的 Sherpa-ONNX 离线流式模型（优先 557M fp32，回退 128M int8）将 .wav / .ogg / .mp3 / .m4a 解码并转写为文本，
     * 供火山豆包 / 阿里云 Qwen 文本大模型零门槛生成结构化会议纪要。
     */
    private fun transcribeAudioLocally(context: Context, file: File, onProgress: (String) -> Unit): String {
        onProgress("步骤 1/2：正在使用本机 Sherpa-ONNX 离线转写音频…")
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        val modelChoice = listOf(SherpaAsrModel.X_ASR_FP32, SherpaAsrModel.X_ASR_INT8).firstOrNull { m ->
            val d = File(baseDir, m.folderRel)
            File(d, m.encoderFile).exists() && File(d, m.decoderFile).exists() &&
                File(d, m.joinerFile).exists() && File(d, "tokens.txt").exists()
        } ?: throw IllegalStateException("未检测到本机 Sherpa 离线语音模型，请先到「同声传译」页一键下载离线模型")

        val pcmFloats = decodeAudioTo16kMonoFloat(file)
        if (pcmFloats.isEmpty()) throw RuntimeException("音频解码为空，请确认文件未损坏")

        val d = File(baseDir, modelChoice.folderRel)
        val recCfg = com.k2fsa.sherpa.onnx.OnlineRecognizerConfig(
            featConfig = com.k2fsa.sherpa.onnx.FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = com.k2fsa.sherpa.onnx.OnlineModelConfig(
                transducer = com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig(
                    encoder = File(d, modelChoice.encoderFile).absolutePath,
                    decoder = File(d, modelChoice.decoderFile).absolutePath,
                    joiner = File(d, modelChoice.joinerFile).absolutePath,
                ),
                tokens = File(d, "tokens.txt").absolutePath,
                numThreads = 4,
                debug = false,
                provider = "cpu",
            ),
            endpointConfig = com.k2fsa.sherpa.onnx.EndpointConfig(
                rule1 = com.k2fsa.sherpa.onnx.EndpointRule(false, 2.4f, 0f),
                rule2 = com.k2fsa.sherpa.onnx.EndpointRule(true, 1.0f, 0f),
                rule3 = com.k2fsa.sherpa.onnx.EndpointRule(false, 0f, 20f),
            ),
            enableEndpoint = true,
            decodingMethod = "greedy_search",
        )

        val recognizer = com.k2fsa.sherpa.onnx.OnlineRecognizer(assetManager = null, config = recCfg)
        val stream = recognizer.createStream()
        val sb = StringBuilder()
        try {
            val chunk = 16000 // 1s
            var offset = 0
            while (offset < pcmFloats.size) {
                val end = minOf(offset + chunk, pcmFloats.size)
                stream.acceptWaveform(pcmFloats.copyOfRange(offset, end), 16000)
                while (recognizer.isReady(stream)) recognizer.decode(stream)
                if (recognizer.isEndpoint(stream)) {
                    val t = recognizer.getResult(stream).text.trim()
                    if (t.isNotEmpty()) sb.append(t).append("\n")
                    recognizer.reset(stream)
                }
                offset = end
            }
            stream.inputFinished()
            while (recognizer.isReady(stream)) recognizer.decode(stream)
            val tail = recognizer.getResult(stream).text.trim()
            if (tail.isNotEmpty()) sb.append(tail)
        } finally {
            runCatching { stream.release() }
            runCatching { recognizer.release() }
        }
        val text = sb.toString().trim()
        if (text.isEmpty()) throw RuntimeException("离线转写未识别到有效人声，请确认录音清晰")
        return text
    }

    private fun decodeAudioTo16kMonoFloat(file: File): FloatArray {
        if (file.extension.equals("wav", ignoreCase = true) && file.length() > 44) {
            val bytes = file.readBytes()
            val bb = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val sampleRate = bb.getInt(24)
            val channels = bb.getShort(22).toInt().coerceAtLeast(1)
            val pcmStart = 44
            val frameCount = (bytes.size - pcmStart) / (2 * channels)
            val mono = FloatArray(frameCount)
            var idx = pcmStart
            for (i in 0 until frameCount) {
                var sum = 0f
                for (c in 0 until channels) {
                    val lo = bytes[idx++].toInt() and 0xFF
                    val hi = bytes[idx++].toInt()
                    sum += ((hi shl 8) or lo).toShort() / 32768.0f
                }
                mono[i] = sum / channels
            }
            return if (sampleRate == 16000) mono else resampleLinear(mono, sampleRate, 16000)
        }

        val extractor = android.media.MediaExtractor()
        extractor.setDataSource(file.absolutePath)
        var trackIdx = -1
        var format: android.media.MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val m = f.getString(android.media.MediaFormat.KEY_MIME) ?: ""
            if (m.startsWith("audio/")) {
                trackIdx = i
                format = f
                break
            }
        }
        if (trackIdx < 0 || format == null) {
            extractor.release()
            throw RuntimeException("无法识别音频轨道：${file.name}")
        }
        extractor.selectTrack(trackIdx)
        val mime = format.getString(android.media.MediaFormat.KEY_MIME)!!
        val srcRate = format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
        val srcCh = format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

        val codec = android.media.MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val pcmOut = ByteArrayOutputStream()
        val info = android.media.MediaCodec.BufferInfo()
        var eosIn = false
        var eosOut = false
        try {
            while (!eosOut) {
                if (!eosIn) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val sz = extractor.readSampleData(buf, 0)
                        if (sz < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosIn = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        val chunk = ByteArray(info.size)
                        outBuf.position(info.offset)
                        outBuf.get(chunk)
                        pcmOut.write(chunk)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        eosOut = true
                    }
                }
            }
        } finally {
            runCatching { codec.stop(); codec.release() }
            runCatching { extractor.release() }
        }
        val raw = pcmOut.toByteArray()
        val frames = raw.size / (2 * srcCh)
        val mono = FloatArray(frames)
        var pos = 0
        for (i in 0 until frames) {
            var sum = 0f
            for (c in 0 until srcCh) {
                val lo = raw[pos++].toInt() and 0xFF
                val hi = raw[pos++].toInt()
                sum += ((hi shl 8) or lo).toShort() / 32768.0f
            }
            mono[i] = sum / srcCh
        }
        return if (srcRate == 16000) mono else resampleLinear(mono, srcRate, 16000)
    }

    private fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate <= 0 || srcRate == dstRate) return input
        val outLen = ((input.size.toLong() * dstRate) / srcRate).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val i0 = srcPos.toInt().coerceIn(0, input.lastIndex)
            val i1 = (i0 + 1).coerceAtMost(input.lastIndex)
            val frac = (srcPos - i0).toFloat()
            out[i] = input[i0] * (1f - frac) + input[i1] * frac
        }
        return out
    }

    private fun runGemini(file: File, cfg: Config, onProgress: (String) -> Unit): String {
        val key = cfg.geminiApiKey.trim()
        if (key.isEmpty()) throw IllegalStateException("请先配置 Gemini API Key")
        val base = cfg.geminiBaseUrl.trim().trimEnd('/').ifEmpty { "https://generativelanguage.googleapis.com" }
        val model = cfg.geminiModel.trim().ifEmpty { "gemini-2.5-flash" }
        val (mime, _) = guessMimeAndFmt(file)
        val raw = file.readBytes()

        val audioPart: JSONObject = if (raw.size <= GEMINI_INLINE_LIMIT) {
            onProgress("正在调用 Gemini ($model) 解析音频 (${raw.size / 1024} KB)…")
            JSONObject().put(
                "inline_data",
                JSONObject()
                    .put("mime_type", mime)
                    .put("data", Base64.encodeToString(raw, Base64.NO_WRAP)),
            )
        } else {
            onProgress("音频较大，正在通过 Gemini Files API 上传…")
            val encKey = URLEncoder.encode(key, "UTF-8")
            val meta = JSONObject().put("file", JSONObject().put("display_name", file.name)).toString().toByteArray()
            val (hdrs, _) = httpRequest(
                "$base/upload/v1beta/files?key=$encKey",
                headers = mapOf(
                    "X-Goog-Upload-Protocol" to "resumable",
                    "X-Goog-Upload-Command" to "start",
                    "X-Goog-Upload-Header-Content-Length" to raw.size.toString(),
                    "X-Goog-Upload-Header-Content-Type" to mime,
                    "Content-Type" to "application/json",
                ),
                body = meta,
                proxyUrl = cfg.proxyUrl,
            )
            val upUrl = hdrs["x-goog-upload-url"] ?: throw RuntimeException("未返回上传地址")
            val (_, upText) = httpRequest(
                upUrl,
                headers = mapOf(
                    "X-Goog-Upload-Offset" to "0",
                    "X-Goog-Upload-Command" to "upload, finalize",
                ),
                body = raw,
                proxyUrl = cfg.proxyUrl,
            )
            val fObj = JSONObject(upText).getJSONObject("file")
            val uri = fObj.getString("uri")
            onProgress("上传完成，正在调用 Gemini ($model) 生成摘要…")
            JSONObject().put("file_data", JSONObject().put("mime_type", mime).put("file_uri", uri))
        }

        val encKey = URLEncoder.encode(key, "UTF-8")
        val encModel = URLEncoder.encode(model, "UTF-8")
        val reqBody = JSONObject().put(
            "contents",
            JSONArray().put(
                JSONObject()
                    .put("role", "user")
                    .put(
                        "parts",
                        JSONArray()
                            .put(JSONObject().put("text", cfg.prompt.ifBlank { DEFAULT_PROMPT }))
                            .put(audioPart),
                    ),
            ),
        ).toString().toByteArray(Charsets.UTF_8)

        val (_, resp) = httpRequest(
            "$base/v1beta/models/$encModel:generateContent?key=$encKey",
            headers = mapOf("Content-Type" to "application/json"),
            body = reqBody,
            proxyUrl = cfg.proxyUrl,
        )
        val candidates = JSONObject(resp).optJSONArray("candidates")
            ?: throw RuntimeException("Gemini 未返回内容：$resp")
        val parts = candidates.getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val t = parts.getJSONObject(i).optString("text", "")
            if (t.isNotEmpty()) sb.append(t).append("\n")
        }
        return sb.toString().trim()
    }

    private fun runOpenAiAudio(file: File, cfg: Config, onProgress: (String) -> Unit): String {
        val key = cfg.openaiApiKey.trim()
        if (key.isEmpty()) throw IllegalStateException("请先配置 OpenAI 兼容 API Key")
        val base = cfg.openaiBaseUrl.trim().trimEnd('/').ifEmpty { "https://api.openai.com/v1" }
        val model = cfg.openaiModel.trim().ifEmpty { "gpt-4o-audio-preview" }
        val (_, fmt) = guessMimeAndFmt(file)
        val raw = file.readBytes()
        onProgress("正在调用 $model（OpenAI 多模态直传）…")

        val body = JSONObject()
            .put("model", model)
            .put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put(
                            "content",
                            JSONArray()
                                .put(JSONObject().put("type", "text").put("text", cfg.prompt.ifBlank { DEFAULT_PROMPT }))
                                .put(
                                    JSONObject()
                                        .put("type", "input_audio")
                                        .put(
                                            "input_audio",
                                            JSONObject()
                                                .put("data", Base64.encodeToString(raw, Base64.NO_WRAP))
                                                .put("format", fmt),
                                        ),
                                ),
                        ),
                ),
            ).toString().toByteArray(Charsets.UTF_8)

        val (_, resp) = httpRequest(
            "$base/chat/completions",
            headers = mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json"),
            body = body,
            proxyUrl = cfg.proxyUrl,
        )
        return parseOpenAiChat(resp)
    }

    private fun runOpenAiWhisper(file: File, cfg: Config, onProgress: (String) -> Unit): String {
        val asrKey = cfg.whisperApiKey.trim().ifEmpty { cfg.openaiApiKey.trim() }
        if (asrKey.isEmpty()) throw IllegalStateException("请先配置 Whisper / OpenAI API Key")
        val asrBase = cfg.whisperBaseUrl.trim().trimEnd('/').ifEmpty { "https://api.openai.com/v1" }
        val asrModel = cfg.whisperAsrModel.trim().ifEmpty { "whisper-1" }
        val (mime, _) = guessMimeAndFmt(file)
        val raw = file.readBytes()

        onProgress("步骤 1/2：正在调用 $asrModel 转写音频…")
        val boundary = "----FiilPodsAndroid${UUID.randomUUID().toString().replace("-", "")}"
        val mp = ByteArrayOutputStream()
        fun addField(name: String, value: String) {
            mp.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
        }
        addField("model", asrModel)
        addField("response_format", "json")
        mp.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${file.name}\"\r\nContent-Type: $mime\r\n\r\n".toByteArray())
        mp.write(raw)
        mp.write("\r\n--$boundary--\r\n".toByteArray())

        val (_, asrResp) = httpRequest(
            "$asrBase/audio/transcriptions",
            headers = mapOf(
                "Authorization" to "Bearer $asrKey",
                "Content-Type" to "multipart/form-data; boundary=$boundary",
            ),
            body = mp.toByteArray(),
            proxyUrl = cfg.proxyUrl,
        )
        val transcript = runCatching { JSONObject(asrResp).optString("text", "") }.getOrDefault(asrResp).trim()
        if (transcript.isEmpty()) throw RuntimeException("ASR 返回为空：$asrResp")

        val llmModel = cfg.whisperLlmModel.trim()
        if (llmModel.isEmpty()) return "## 原始逐字稿 ($asrModel)\n\n$transcript"

        val llmBase = cfg.whisperLlmBaseUrl.trim().trimEnd('/').ifEmpty { asrBase }
        val llmKey = cfg.whisperLlmApiKey.trim().ifEmpty { asrKey }
        onProgress("步骤 2/2：转写完成，正在调用 $llmModel 生成摘要…")
        val chatBody = JSONObject()
            .put("model", llmModel)
            .put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", "请将以下录音转写文本整理为核心摘要、待办结论和可读文稿（Markdown）：\n\n$transcript"),
                ),
            ).toString().toByteArray(Charsets.UTF_8)

        val (_, chatResp) = httpRequest(
            "$llmBase/chat/completions",
            headers = mapOf("Authorization" to "Bearer $llmKey", "Content-Type" to "application/json"),
            body = chatBody,
            proxyUrl = cfg.proxyUrl,
        )
        return "${parseOpenAiChat(chatResp)}\n\n---\n\n### 原始逐字稿 ($asrModel)\n\n$transcript"
    }

    fun summarizeTranscriptText(
        transcript: String,
        cfg: Config,
        onProgress: (String) -> Unit,
    ): String {
        val clean = transcript.trim()
        if (clean.isEmpty()) throw IllegalArgumentException("字幕内容为空，无法生成会议纪要")
        val promptText =
            "请根据以下同声传译/会议实时字幕，用中文输出结构化会议纪要（Markdown）：\n" +
                "1. **核心摘要**：3~5 条要点概括会议/视频核心内容。\n" +
                "2. **关键结论与待办**：列出明确结论或行动项（没有则写「无」）。\n" +
                "3. **整理后的精简记录**：修正口语断句，按时间脉络梳理清晰。\n\n" +
                "---\n\n$clean"

        return when (cfg.provider) {
            PROVIDER_GEMINI -> {
                val key = cfg.geminiApiKey.trim()
                if (key.isEmpty()) throw IllegalStateException("请先在「设置 → AI 转写模型配置」中填写 Gemini API Key")
                val base = cfg.geminiBaseUrl.trim().trimEnd('/').ifEmpty { "https://generativelanguage.googleapis.com" }
                val model = cfg.geminiModel.trim().ifEmpty { "gemini-2.5-flash" }
                onProgress("正在调用 Gemini ($model) 整理同传会议纪要…")
                val encKey = URLEncoder.encode(key, "UTF-8")
                val encModel = URLEncoder.encode(model, "UTF-8")
                val reqBody = JSONObject().put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", promptText))),
                    ),
                ).toString().toByteArray(Charsets.UTF_8)
                val (_, resp) = httpRequest(
                    "$base/v1beta/models/$encModel:generateContent?key=$encKey",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = reqBody,
                    proxyUrl = cfg.proxyUrl,
                )
                val candidates = JSONObject(resp).optJSONArray("candidates")
                    ?: throw RuntimeException("Gemini 未返回内容：$resp")
                val parts = candidates.getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                val sb = StringBuilder()
                for (i in 0 until parts.length()) {
                    val t = parts.getJSONObject(i).optString("text", "")
                    if (t.isNotEmpty()) sb.append(t).append("\n")
                }
                sb.toString().trim()
            }
            PROVIDER_QWEN -> {
                val key = cfg.qwenApiKey.trim()
                if (key.isEmpty()) throw IllegalStateException("请先在「设置 → AI 转写模型配置」中填写阿里云 Qwen API Key")
                val base = cfg.qwenBaseUrl.trim().trimEnd('/').ifEmpty { "https://dashscope.aliyuncs.com/compatible-mode/v1" }
                val model = cfg.qwenModel.trim().ifEmpty { "qwen-plus" }
                onProgress("正在调用阿里云通义千问 ($model) 生成会议纪要…")
                val chatBody = JSONObject()
                    .put("model", model)
                    .put(
                        "messages",
                        JSONArray().put(JSONObject().put("role", "user").put("content", promptText)),
                    ).toString().toByteArray(Charsets.UTF_8)
                val (_, chatResp) = httpRequest(
                    "$base/chat/completions",
                    headers = mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json"),
                    body = chatBody,
                    proxyUrl = cfg.proxyUrl,
                )
                parseOpenAiChat(chatResp)
            }
            PROVIDER_DOUBAO -> {
                val key = cfg.doubaoApiKey.trim()
                if (key.isEmpty()) throw IllegalStateException("请先在「设置 → AI 转写模型配置」中填写火山引擎豆包 API Key")
                val base = cfg.doubaoBaseUrl.trim().trimEnd('/').ifEmpty { "https://ark.cn-beijing.volces.com/api/v3" }
                val model = cfg.doubaoModel.trim().ifEmpty { "doubao-1-5-pro-32k-250115" }
                onProgress("正在调用火山引擎豆包 ($model) 生成会议纪要…")
                val chatBody = JSONObject()
                    .put("model", model)
                    .put(
                        "messages",
                        JSONArray().put(JSONObject().put("role", "user").put("content", promptText)),
                    ).toString().toByteArray(Charsets.UTF_8)
                val (_, chatResp) = httpRequest(
                    "$base/chat/completions",
                    headers = mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json"),
                    body = chatBody,
                    proxyUrl = cfg.proxyUrl,
                )
                parseOpenAiChat(chatResp)
            }
            else -> {
                val llmKey = cfg.whisperLlmApiKey.trim()
                    .ifEmpty { cfg.openaiApiKey.trim() }
                    .ifEmpty { cfg.whisperApiKey.trim() }
                if (llmKey.isEmpty()) throw IllegalStateException("请先在「设置 → AI 转写模型配置」中填写 API Key")
                val llmBase = cfg.whisperLlmBaseUrl.trim()
                    .ifEmpty { cfg.openaiBaseUrl.trim() }
                    .ifEmpty { "https://api.openai.com/v1" }
                    .trimEnd('/')
                val llmModel = cfg.whisperLlmModel.trim().ifEmpty { "gpt-4o-mini" }
                onProgress("正在调用 $llmModel 整理同传会议纪要…")
                val chatBody = JSONObject()
                    .put("model", llmModel)
                    .put(
                        "messages",
                        JSONArray().put(JSONObject().put("role", "user").put("content", promptText)),
                    ).toString().toByteArray(Charsets.UTF_8)
                val (_, chatResp) = httpRequest(
                    "$llmBase/chat/completions",
                    headers = mapOf("Authorization" to "Bearer $llmKey", "Content-Type" to "application/json"),
                    body = chatBody,
                    proxyUrl = cfg.proxyUrl,
                )
                parseOpenAiChat(chatResp)
            }
        }
    }

    private fun parseOpenAiChat(resp: String): String {
        val choices = JSONObject(resp).optJSONArray("choices")
            ?: throw RuntimeException("模型未返回 choices：$resp")
        return choices.getJSONObject(0).getJSONObject("message").optString("content", "").trim()
    }
}
