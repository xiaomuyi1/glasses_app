package com.xalgo.factorytest

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.io.FileOutputStream

/**
 * Offline English speech from the Piper lessac voice bundled in assets.
 * espeak-ng needs a real directory, so the voice is copied into app storage
 * on first use. No network and no preinstalled Android voice are required.
 */
class EnglishTts(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val thread = HandlerThread("english-tts").also { it.start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var tts: OfflineTts? = null

    fun prepare(
        onStatus: (String) -> Unit = {},
        onReady: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        if (closed) return
        handler.post {
            if (closed) return@post
            try {
                ensure(onStatus)
                main.post { if (!closed) onReady() }
            } catch (e: Exception) {
                fail(onError, e)
            } catch (e: LinkageError) {
                fail(onError, e)
            }
        }
    }

    fun synthesize(
        text: String,
        wav: File,
        onStatus: (String) -> Unit,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (closed) return
        handler.post {
            if (closed) return@post
            try {
                val spoken = text.replace('\r', ' ').replace('\n', ' ').trim()
                if (spoken.isEmpty()) throw IllegalArgumentException("英语内容为空")
                val engine = ensure(onStatus)
                status(onStatus, "正在合成英语语音…")
                val audio = engine.generate(spoken, 0, 1.0f)
                if (audio.samples.isEmpty()) throw IllegalStateException("英语语音合成结果为空")
                if (wav.exists() && !wav.delete()) throw IllegalStateException("无法更新英语语音文件")
                wav.parentFile?.mkdirs()
                if (!audio.save(wav.absolutePath) || !wav.isFile || wav.length() <= 44L) {
                    throw IllegalStateException("英语语音文件没有生成")
                }
                main.post { if (!closed) onSuccess() }
            } catch (e: Exception) {
                fail(onError, e)
            } catch (e: LinkageError) {
                fail(onError, e)
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        handler.post {
            try {
                tts?.release()
            } catch (_: Exception) {
            }
            tts = null
            thread.quitSafely()
        }
    }

    private fun ensure(onStatus: (String) -> Unit): OfflineTts {
        tts?.let { return it }
        status(onStatus, "正在准备内置英语语音…")
        val root = ensureModel()
        status(onStatus, "正在加载内置英语语音…")
        val engine = createEngine(root)
        tts = engine
        return engine
    }

    private fun createEngine(root: File): OfflineTts {
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = File(root, "en_US-lessac-medium.onnx").absolutePath,
                    lexicon = "",
                    tokens = File(root, "tokens.txt").absolutePath,
                    dataDir = File(root, "espeak-ng-data").absolutePath,
                    dictDir = "",
                    noiseScale = 0.667f,
                    noiseScaleW = 0.8f,
                    lengthScale = 1.0f
                ),
                numThreads = 2,
                debug = false,
                provider = "cpu"
            ),
            maxNumSentences = 1
        )
        val engine = OfflineTts(null, config)
        val rate = engine.sampleRate()
        if (rate != SAMPLE_RATE) {
            engine.release()
            throw IllegalStateException("英语语音采样率异常：$rate")
        }
        return engine
    }

    private fun ensureModel(): File {
        val root = File(appContext.filesDir, "en-tts")
        val stamp = File(root, ".stamp")
        if (isReady(root, stamp)) return root
        if (root.exists()) root.deleteRecursively()
        copyAssetDir(ASSET_ROOT, root)
        if (!isReady(root, stamp, requireStamp = false)) {
            root.deleteRecursively()
            throw IllegalStateException("内置英语语音数据不完整")
        }
        stamp.writeText(MODEL_STAMP)
        return root
    }

    private fun isReady(root: File, stamp: File, requireStamp: Boolean = true): Boolean {
        if (requireStamp && (!stamp.isFile || stamp.readText() != MODEL_STAMP)) return false
        val onnx = File(root, "en_US-lessac-medium.onnx")
        val tokens = File(root, "tokens.txt")
        val phontab = File(root, "espeak-ng-data/phontab")
        return onnx.isFile && onnx.length() == ONNX_BYTES &&
            tokens.isFile && tokens.length() == TOKENS_BYTES &&
            phontab.isFile && phontab.length() == PHONTAB_BYTES
    }

    private fun copyAssetDir(assetPath: String, dest: File) {
        val children = appContext.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            val parent = dest.parentFile ?: throw IllegalStateException("无法创建英语语音目录")
            if (!parent.isDirectory && !parent.mkdirs()) {
                throw IllegalStateException("无法创建英语语音目录")
            }
            appContext.assets.open(assetPath).use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output, 1 shl 20) }
            }
            return
        }
        if (!dest.isDirectory && !dest.mkdirs()) {
            throw IllegalStateException("无法创建英语语音目录")
        }
        for (child in children) {
            copyAssetDir("$assetPath/$child", File(dest, child))
        }
    }

    private fun status(onStatus: (String) -> Unit, message: String) {
        main.post { if (!closed) onStatus(message) }
    }

    private fun fail(onError: (String) -> Unit, error: Throwable) {
        val reason = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        main.post { if (!closed) onError(reason) }
    }

    private companion object {
        const val ASSET_ROOT = "en-tts"
        const val MODEL_STAMP = "piper-en_US-lessac-medium-1.13.8"
        const val SAMPLE_RATE = 22050
        const val ONNX_BYTES = 63_149_198L
        const val TOKENS_BYTES = 921L
        const val PHONTAB_BYTES = 55_796L
    }
}
