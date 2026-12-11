package com.xalgo.factorytest

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Offline Chinese-to-English translation for factory playback.
 * The Opus-MT model is bundled in assets and copied into app storage on first use.
 */
object ChineseToEnglish {
    const val MAX_CHARS = 200

    private const val MAX_SOURCE_PIECES = 192
    private const val MAX_NEW_TOKENS = 160
    private const val VOCAB = 65001
    private const val PAD_ID = 65000
    private const val EOS_ID = 0
    private const val UNK_ID = 1
    private const val LAYERS = 6
    private const val HEADS = 8
    private const val HEAD_DIM = 64
    private const val HIDDEN = 512

    private val charLen = intArrayOf(1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 2, 2, 3, 4)
    private val wordSpace = byteArrayOf(0xE2.toByte(), 0x96.toByte(), 0x81.toByte())
    private val replacement = byteArrayOf(0xEF.toByte(), 0xBF.toByte(), 0xBD.toByte())

    @Volatile private var ready = false
    private lateinit var env: OrtEnvironment
    private lateinit var encoder: OrtSession
    private lateinit var decoder: OrtSession
    private lateinit var trie: IntArray
    private lateinit var norm: ByteArray
    private lateinit var edgeByte: ByteArray
    private lateinit var edgeChild: IntArray
    private lateinit var edgeScore: FloatArray
    private lateinit var edgeVocab: IntArray
    private lateinit var offsets: IntArray
    private lateinit var counts: IntArray
    private lateinit var pieces: Array<String>
    private var unkScore = 0.0

    fun translate(context: Context, source: String): Pair<String, String> = synchronized(this) {
        val text = source.trim()
        require(text.isNotEmpty()) { "中文内容为空" }
        require(text.length <= MAX_CHARS) { "中文请控制在 $MAX_CHARS 字以内" }
        ensureLoaded(context.applicationContext)
        val english = accept(text, decode(encode(text)))
        "本地模型" to english
    }

    private fun ensureLoaded(context: Context) {
        if (ready) return
        val encoderFile = ensureFile(context, "zhen/encoder.onnx", "encoder.onnx")
        val decoderFile = ensureFile(context, "zhen/decoder.onnx", "decoder.onnx")
        val tokenizerFile = ensureFile(context, "zhen/tokenizer.bin", "tokenizer.bin")
        val reverseFile = ensureFile(context, "zhen/reverse.bin", "reverse.bin")
        loadTokenizer(tokenizerFile.readBytes(), reverseFile.readBytes())
        val options = OrtSession.SessionOptions()
        var loadedEncoder: OrtSession? = null
        try {
            options.setIntraOpNumThreads(4)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            val environment = OrtEnvironment.getEnvironment()
            loadedEncoder = environment.createSession(encoderFile.absolutePath, options)
            val loadedDecoder = environment.createSession(decoderFile.absolutePath, options)
            env = environment
            encoder = loadedEncoder
            decoder = loadedDecoder
            ready = true
        } catch (e: Exception) {
            try { loadedEncoder?.close() } catch (_: Exception) {}
            throw IllegalStateException("本地翻译模型加载失败：${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            options.close()
        }
    }

    private fun ensureFile(context: Context, asset: String, name: String): File {
        val dir = File(context.filesDir, "zhen")
        if (!dir.isDirectory && !dir.mkdirs()) throw IllegalStateException("无法创建模型目录")
        val dest = File(dir, name)
        val expected = context.assets.openFd(asset).use { it.length }
        if (dest.isFile && dest.length() == expected) return dest
        val tmp = File(dir, "$name.tmp")
        if (tmp.exists()) tmp.delete()
        context.assets.open(asset).use { input ->
            tmp.outputStream().use { output -> input.copyTo(output, 1024 * 1024) }
        }
        if (tmp.length() != expected) {
            tmp.delete()
            throw IllegalStateException("模型文件不完整：$name")
        }
        if (dest.exists() && !dest.delete()) throw IllegalStateException("无法更新模型文件：$name")
        if (!tmp.renameTo(dest)) throw IllegalStateException("无法保存模型文件：$name")
        return dest
    }

    private fun loadTokenizer(blob: ByteArray, reverse: ByteArray) {
        require(blob.size >= 12 && blob[0] == 'Z'.code.toByte() && blob[1] == '2'.code.toByte() &&
            blob[2] == 'E'.code.toByte() && blob[3] == '1'.code.toByte()) { "分词模型格式不对" }
        val cmapLen = u32(blob, 4).toInt()
        val cmapStart = 8
        val trieBytes = u32(blob, cmapStart).toInt()
        val trieCount = trieBytes / 4
        val loadedTrie = IntArray(trieCount)
        var pos = cmapStart + 4
        for (i in 0 until trieCount) {
            loadedTrie[i] = i32(blob, pos)
            pos += 4
        }
        val normStart = cmapStart + 4 + trieBytes
        val normEnd = cmapStart + cmapLen
        val loadedNorm = blob.copyOfRange(normStart, normEnd)
        pos = 8 + cmapLen
        val nodeCount = u32(blob, pos).toInt()
        val edgeCount = u32(blob, pos + 4).toInt()
        pos += 8
        val bytes = ByteArray(edgeCount)
        val child = IntArray(edgeCount)
        val score = FloatArray(edgeCount)
        val vocab = IntArray(edgeCount)
        for (i in 0 until edgeCount) {
            bytes[i] = blob[pos]
            child[i] = i32(blob, pos + 1)
            score[i] = Float.fromBits(i32(blob, pos + 5))
            vocab[i] = i32(blob, pos + 9)
            pos += 13
        }
        val loadedOffsets = IntArray(nodeCount)
        for (i in 0 until nodeCount) {
            loadedOffsets[i] = u32(blob, pos).toInt()
            pos += 4
        }
        val loadedCounts = IntArray(nodeCount)
        for (i in 0 until nodeCount) {
            loadedCounts[i] = u16(blob, pos)
            pos += 2
        }
        val loadedPieces = ArrayList<String>(VOCAB)
        var rp = 0
        while (rp + 2 <= reverse.size) {
            val n = u16(reverse, rp)
            rp += 2
            require(rp + n <= reverse.size) { "词表不完整" }
            loadedPieces.add(String(reverse, rp, n, Charsets.UTF_8))
            rp += n
        }
        require(loadedPieces.size == VOCAB) { "词表数量不对：${loadedPieces.size}" }
        trie = loadedTrie
        norm = loadedNorm
        edgeByte = bytes
        edgeChild = child
        edgeScore = score
        edgeVocab = vocab
        offsets = loadedOffsets
        counts = loadedCounts
        pieces = loadedPieces.toTypedArray()
        unkScore = Float.fromBits(i32(blob, pos)).toDouble()
    }

    private fun encode(text: String): LongArray {
        val ids = encodePieces(text)
        val kept = if (ids.size > MAX_SOURCE_PIECES) ids.subList(0, MAX_SOURCE_PIECES) else ids
        val out = LongArray(kept.size + 1)
        for (i in kept.indices) out[i] = kept[i].toLong()
        out[kept.size] = EOS_ID.toLong()
        return out
    }

    private fun encodePieces(text: String): ArrayList<Int> {
        val data = normalize(text)
        val size = data.size
        val scores = DoubleArray(size + 1) { Double.NEGATIVE_INFINITY }
        val starts = IntArray(size + 1) { -1 }
        val ids = IntArray(size + 1) { -1 }
        val reachable = BooleanArray(size + 1)
        scores[0] = 0.0
        reachable[0] = true
        var pos = 0
        while (pos < size) {
            if (!reachable[pos]) {
                pos++
                continue
            }
            var span = charLen[(data[pos].toInt() and 0xFF) ushr 4]
            if (pos + span > size) span = 1
            var exact = false
            var node = 0
            var key = pos
            val base = scores[pos]
            while (key < size) {
                val edge = findEdge(node, data[key].toInt() and 0xFF) ?: break
                node = edgeChild[edge]
                key++
                val id = edgeVocab[edge]
                if (id >= 0) {
                    val next = base + edgeScore[edge].toDouble()
                    if (next > scores[key]) {
                        scores[key] = next
                        starts[key] = pos
                        ids[key] = id
                        reachable[key] = true
                    }
                    if (key - pos == span) exact = true
                }
            }
            if (!exact) {
                val end = pos + span
                val next = base + unkScore
                if (next > scores[end]) {
                    scores[end] = next
                    starts[end] = pos
                    ids[end] = UNK_ID
                    reachable[end] = true
                }
            }
            pos++
            while (pos < size && !reachable[pos]) pos++
        }
        val out = ArrayList<Int>()
        var cur = size
        var guard = 0
        while (cur > 0 && guard <= size) {
            val start = starts[cur]
            if (start < 0) throw IllegalStateException("分词失败")
            out.add(ids[cur])
            cur = start
            guard++
        }
        out.reverse()
        return out
    }

    private fun normalize(text: String): ByteArray {
        val data = text.toByteArray(Charsets.UTF_8)
        var consumed = 0
        while (consumed < data.size) {
            val (rep, n) = normalizePrefix(data, consumed)
            if (!(rep.size == 1 && rep[0] == 0x20.toByte())) break
            consumed += n
        }
        if (consumed >= data.size) return ByteArray(0)
        val out = ArrayList<Byte>(data.size + 16)
        appendBytes(out, wordSpace)
        var prevSpace = true
        while (consumed < data.size) {
            val (rep, n) = normalizePrefix(data, consumed)
            var from = 0
            if (prevSpace) while (from < rep.size && rep[from] == 0x20.toByte()) from++
            if (from < rep.size) {
                for (i in from until rep.size) {
                    if (rep[i] == 0x20.toByte()) appendBytes(out, wordSpace) else out.add(rep[i])
                }
                prevSpace = rep[rep.size - 1] == 0x20.toByte()
            }
            consumed += n
        }
        while (out.size >= wordSpace.size && endsWith(out, wordSpace)) {
            repeat(wordSpace.size) { out.removeAt(out.lastIndex) }
        }
        return ByteArray(out.size) { out[it] }
    }

    private fun normalizePrefix(data: ByteArray, start: Int): Pair<ByteArray, Int> {
        var longest = 0
        var value = 0
        for ((candidate, length) in commonPrefix(data, start, data.size - start)) {
            if (length > longest) {
                longest = length
                value = candidate
            }
        }
        if (longest == 0) {
            val first = data[start].toInt() and 0xFF
            val need = charLen[first ushr 4]
            var ok = need <= data.size - start
            if (ok && need > 1) {
                for (j in 1 until need) {
                    if ((data[start + j].toInt() and 0xC0) != 0x80) {
                        ok = false
                        break
                    }
                }
            }
            if (!ok) return replacement to 1
            return data.copyOfRange(start, start + need) to need
        }
        var end = value
        while (end < norm.size && norm[end] != 0.toByte()) end++
        return norm.copyOfRange(value, end) to longest
    }

    private fun commonPrefix(data: ByteArray, start: Int, length: Int): List<Pair<Int, Int>> {
        val found = ArrayList<Pair<Int, Int>>(4)
        var nodePos = 0
        var unit = trie[nodePos]
        nodePos = nodePos xor dartOffset(unit)
        var i = 0
        while (i < length) {
            val b = data[start + i].toInt() and 0xFF
            nodePos = nodePos xor b
            if (nodePos < 0 || nodePos >= trie.size) break
            unit = trie[nodePos]
            if (dartLabel(unit) != b) break
            nodePos = nodePos xor dartOffset(unit)
            if (hasLeaf(unit)) {
                if (nodePos < 0 || nodePos >= trie.size) break
                found.add(dartValue(trie[nodePos]) to (i + 1))
                if (found.size >= 64) break
            }
            i++
        }
        return found
    }

    private fun findEdge(node: Int, byte: Int): Int? {
        val origin = offsets[node]
        val count = counts[node]
        var lo = 0
        var hi = count
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val value = edgeByte[origin + mid].toInt() and 0xFF
            if (value < byte) lo = mid + 1 else hi = mid
        }
        if (lo < count && (edgeByte[origin + lo].toInt() and 0xFF) == byte) return origin + lo
        return null
    }

    private fun decode(source: LongArray): String {
        val src = source.size
        val mask = LongArray(src) { 1L }
        val idsTensor = longTensor(source, longArrayOf(1, src.toLong()))
        val maskTensor = longTensor(mask, longArrayOf(1, src.toLong()))
        val hidden = try {
            encoder.run(mapOf("input_ids" to idsTensor, "attention_mask" to maskTensor)).use { result ->
                copyFloats(namedTensor(result, "last_hidden_state"))
            }
        } finally {
            idsTensor.close()
            maskTensor.close()
        }
        val headFloats = HEADS * HEAD_DIM
        var pastLen = 1
        val decKey = Array(LAYERS) { FloatArray(headFloats) }
        val decVal = Array(LAYERS) { FloatArray(headFloats) }
        val encKey = Array(LAYERS) { FloatArray(src * headFloats) }
        val encVal = Array(LAYERS) { FloatArray(src * headFloats) }
        var token = longArrayOf(PAD_ID.toLong())
        var useCache = false
        val generated = ArrayList<Int>(64)
        for (step in 0 until MAX_NEW_TOKENS) {
            val feeds = HashMap<String, OnnxTensor>(4 + LAYERS * 4)
            try {
                feeds["encoder_attention_mask"] = longTensor(mask, longArrayOf(1, src.toLong()))
                feeds["input_ids"] = longTensor(token, longArrayOf(1, token.size.toLong()))
                feeds["encoder_hidden_states"] = floatTensor(hidden, longArrayOf(1, src.toLong(), HIDDEN.toLong()))
                feeds["use_cache_branch"] = OnnxTensor.createTensor(env, booleanArrayOf(useCache))
                for (layer in 0 until LAYERS) {
                    feeds["past_key_values.$layer.decoder.key"] =
                        floatTensor(decKey[layer], longArrayOf(1, HEADS.toLong(), pastLen.toLong(), HEAD_DIM.toLong()))
                    feeds["past_key_values.$layer.decoder.value"] =
                        floatTensor(decVal[layer], longArrayOf(1, HEADS.toLong(), pastLen.toLong(), HEAD_DIM.toLong()))
                    feeds["past_key_values.$layer.encoder.key"] =
                        floatTensor(encKey[layer], longArrayOf(1, HEADS.toLong(), src.toLong(), HEAD_DIM.toLong()))
                    feeds["past_key_values.$layer.encoder.value"] =
                        floatTensor(encVal[layer], longArrayOf(1, HEADS.toLong(), src.toLong(), HEAD_DIM.toLong()))
                }
                decoder.run(feeds).use { result ->
                    val id = argmax(namedTensor(result, "logits"))
                    for (layer in 0 until LAYERS) {
                        decKey[layer] = copyFloats(namedTensor(result, "present.$layer.decoder.key"))
                        decVal[layer] = copyFloats(namedTensor(result, "present.$layer.decoder.value"))
                        if (step == 0) {
                            encKey[layer] = copyFloats(namedTensor(result, "present.$layer.encoder.key"))
                            encVal[layer] = copyFloats(namedTensor(result, "present.$layer.encoder.value"))
                        }
                    }
                    pastLen = decKey[0].size / headFloats
                    if (id == EOS_ID) return detokenize(generated)
                    generated.add(id)
                    token = longArrayOf(id.toLong())
                    useCache = true
                }
            } finally {
                feeds.values.forEach { tensor ->
                    try { tensor.close() } catch (_: Exception) {}
                }
            }
        }
        return detokenize(generated)
    }

    private fun argmax(logits: OnnxTensor): Int {
        val values = copyFloats(logits)
        val shape = logits.info.shape
        val vocab = shape[shape.size - 1].toInt()
        val offset = (values.size - vocab).coerceAtLeast(0)
        var best = Float.NEGATIVE_INFINITY
        var bestId = EOS_ID
        for (i in 0 until vocab) {
            if (i == PAD_ID) continue
            val value = values[offset + i]
            if (value > best) {
                best = value
                bestId = i
            }
        }
        return bestId
    }

    private fun detokenize(ids: List<Int>): String {
        val text = StringBuilder()
        for (id in ids) {
            if (id <= 0 || id >= pieces.size || id >= PAD_ID) continue
            text.append(pieces[id])
        }
        return text.toString().replace('\u2581', ' ').trim()
    }

    private fun accept(source: String, translated: String): String {
        val out = translated.trim()
        if (out.isEmpty()) throw IllegalStateException("译文为空")
        if (out == source && source.any { it.code in 0x4E00..0x9FFF }) {
            throw IllegalStateException("译文仍是中文")
        }
        return out
    }

    private fun longTensor(values: LongArray, shape: LongArray): OnnxTensor {
        val buffer = directLongs(values.size)
        buffer.put(values)
        buffer.rewind()
        return OnnxTensor.createTensor(env, buffer, shape)
    }

    private fun floatTensor(values: FloatArray, shape: LongArray): OnnxTensor {
        val buffer = directFloats(values.size)
        buffer.put(values)
        buffer.rewind()
        return OnnxTensor.createTensor(env, buffer, shape)
    }

    private fun directLongs(count: Int): LongBuffer {
        return ByteBuffer.allocateDirect(count * Long.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asLongBuffer()
    }

    private fun directFloats(count: Int): FloatBuffer {
        return ByteBuffer.allocateDirect(count * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
    }

    private fun copyFloats(tensor: OnnxTensor): FloatArray {
        val buffer = tensor.floatBuffer
        buffer.rewind()
        val out = FloatArray(buffer.remaining())
        buffer.get(out)
        return out
    }

    private fun namedTensor(result: OrtSession.Result, name: String): OnnxTensor {
        val value = result.get(name).orElse(null)
            ?: throw IllegalStateException("模型输出缺失：$name")
        return value as OnnxTensor
    }

    private fun appendBytes(out: ArrayList<Byte>, bytes: ByteArray) {
        for (b in bytes) out.add(b)
    }

    private fun endsWith(data: List<Byte>, suffix: ByteArray): Boolean {
        if (data.size < suffix.size) return false
        val start = data.size - suffix.size
        for (i in suffix.indices) if (data[start + i] != suffix[i]) return false
        return true
    }

    private fun u16(data: ByteArray, index: Int): Int {
        return (data[index].toInt() and 0xFF) or ((data[index + 1].toInt() and 0xFF) shl 8)
    }

    private fun u32(data: ByteArray, index: Int): Long {
        return (data[index].toLong() and 0xFF) or
            ((data[index + 1].toLong() and 0xFF) shl 8) or
            ((data[index + 2].toLong() and 0xFF) shl 16) or
            ((data[index + 3].toLong() and 0xFF) shl 24)
    }

    private fun i32(data: ByteArray, index: Int): Int = u32(data, index).toInt()

    private fun bits(unit: Int): Long = unit.toLong() and 0xFFFFFFFFL

    private fun hasLeaf(unit: Int): Boolean = ((bits(unit) ushr 8) and 1L) == 1L

    private fun dartValue(unit: Int): Int = (bits(unit) and 0x7FFFFFFFL).toInt()

    private fun dartLabel(unit: Int): Int = (bits(unit) and 0x800000FFL).toInt()

    private fun dartOffset(unit: Int): Int {
        val value = bits(unit)
        val shift = ((value and 512L) ushr 6).toInt()
        return ((value ushr 10) shl shift).toInt()
    }
}
