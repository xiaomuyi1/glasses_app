package com.xalgo.factorytest

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileOutputStream

/**
 * Offline Chinese speech recognition for the glasses' 16 kHz mono PCM.
 * The Vosk small-cn model is bundled in assets and copied into app storage
 * on first use. No network access is required.
 */
class ChineseAsr(
    context: Context,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onError: (String) -> Unit
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val thread = HandlerThread("chinese-asr").also { it.start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var paused = false
    @Volatile private var closed = false
    @Volatile private var epoch = 0
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var partialStableMs = 0
    private var lastPartial = ""

    fun start() {
        handler.post {
            if (closed) return@post
            try {
                LibVosk.setLogLevel(LogLevel.WARNINGS)
                status("正在准备离线中文识别…")
                val dir = ensureModel()
                status("正在加载离线中文识别…")
                val loaded = Model(dir.absolutePath)
                val rec = Recognizer(loaded, 16_000f)
                if (closed) {
                    rec.close()
                    loaded.close()
                    return@post
                }
                model = loaded
                recognizer = rec
                status("离线中文识别已就绪")
            } catch (e: Exception) {
                error("中文识别加载失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun push(pcm: ByteArray) {
        if (closed || paused || pcm.isEmpty()) return
        val ticket = epoch
        handler.post {
            val rec = recognizer ?: return@post
            if (paused || closed || ticket != epoch) return@post
            try {
                val ended = rec.acceptWaveForm(pcm, pcm.size)
                if (ended) {
                    val text = normalize(jsonField(rec.result, "text"))
                    lastPartial = ""
                    partialStableMs = 0
                    if (text.isNotEmpty()) finalText(text)
                } else {
                    val partial = normalize(jsonField(rec.partialResult, "partial"))
                    if (partial != lastPartial) {
                        lastPartial = partial
                        partialStableMs = 0
                        if (partial.isNotEmpty()) partialText(partial)
                    } else if (partial.isNotEmpty()) {
                        partialStableMs += pcm.size / 2 * 1000 / 16_000
                        if (partialStableMs >= 1_200) {
                            val text = normalize(jsonField(rec.finalResult, "text"))
                            lastPartial = ""
                            partialStableMs = 0
                            try { rec.reset() } catch (_: Exception) {}
                            if (text.isNotEmpty()) finalText(text)
                        }
                    }
                }
            } catch (e: Exception) {
                error("中文识别异常：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun setPaused(value: Boolean) {
        if (value) epoch++
        paused = value
        handler.post {
            if (!value || closed) return@post
            try { recognizer?.reset() } catch (_: Exception) {}
            lastPartial = ""
            partialStableMs = 0
        }
    }

    override fun close() {
        closed = true
        paused = true
        handler.post {
            try { recognizer?.close() } catch (_: Exception) {}
            try { model?.close() } catch (_: Exception) {}
            recognizer = null
            model = null
            thread.quitSafely()
        }
    }

    private fun ensureModel(): File {
        val root = File(appContext.filesDir, "vosk-cn")
        val stamp = File(root, ".stamp")
        val current = if (stamp.isFile) stamp.readText() else ""
        if (current != MODEL_STAMP) {
            root.deleteRecursively()
        }
        for ((rel, size) in MODEL_FILES) {
            val dest = File(root, rel)
            if (dest.isFile && dest.length() == size) continue
            dest.parentFile?.mkdirs()
                ?: throw IllegalStateException("无法创建识别模型目录")
            appContext.assets.open("vosk-cn/$rel").use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output, 1 shl 20) }
            }
            if (dest.length() != size) throw IllegalStateException("识别模型不完整：$rel")
        }
        stamp.writeText(MODEL_STAMP)
        return root
    }

    private fun status(message: String) = main.post { if (!closed) onStatus(message) }
    private fun partialText(text: String) = main.post { if (!closed) onPartial(text) }
    private fun finalText(text: String) = main.post { if (!closed) onFinal(text) }
    private fun error(message: String) = main.post { if (!closed) onError(message) }

    private fun jsonField(json: String, key: String): String = try {
        JSONObject(json).optString(key)
    } catch (_: Exception) {
        ""
    }

    private fun normalize(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val joined = trimmed.replace(CJK_SPACE, "")
        val text = joined.replace(MULTI_SPACE, " ").trim()
        return if (text.any { it.code in 0x4E00..0x9FFF }) text else ""
    }

    private companion object {
        val CJK_SPACE = Regex("(?<=[\\u4E00-\\u9FFF])\\s+(?=[\\u4E00-\\u9FFF])")
        val MULTI_SPACE = Regex("\\s+")
        const val MODEL_STAMP = "2"
        val MODEL_FILES = listOf(
            "am/final.mdl" to 15_901_896L,
            "conf/mfcc.conf" to 153L,
            "conf/model.conf" to 289L,
            "graph/Gr.fst" to 26_082_259L,
            "graph/HCLr.fst" to 16_158_762L,
            "graph/disambig_tid.int" to 234L,
            "graph/phones/word_boundary.int" to 7_161L,
            "ivector/final.dubm" to 168_048L,
            "ivector/final.ie" to 9_927_287L,
            "ivector/final.mat" to 44_975L,
            "ivector/global_cmvn.stats" to 1_090L,
            "ivector/online_cmvn.conf" to 0L,
            "ivector/splice.conf" to 35L
        )
    }
}
