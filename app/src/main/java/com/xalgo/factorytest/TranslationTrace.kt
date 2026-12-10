package com.xalgo.factorytest

import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight, non-blocking trace for the translation audio downlink.
 *
 * Callers only append a string to a queue; a dedicated thread flushes it to
 * [translation_*.log] under the app's external files dir every 250 ms, so the
 * main thread and the GATT thread never touch the disk.
 */
object TranslationTrace {
    private const val TAG = "TransAudio"
    private const val FLUSH_MS = 250L
    private const val MAX_QUEUED_LINES = 4_000

    private val lines = ConcurrentLinkedQueue<String>()
    private val queued = AtomicInteger(0)
    private val lock = Any()
    @Volatile private var startedAt = SystemClock.elapsedRealtime()
    @Volatile private var sessionFile: File? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var writer: BufferedWriter? = null

    /** Starts a fresh session file. Safe to call again; the previous one is closed. */
    fun start(context: Context): File? = synchronized(lock) {
        closeLocked()
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
        val dir = File(base, "translation_trace").apply { mkdirs() }
        val name = "translation_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".log"
        val file = File(dir, name)
        try {
            writer = BufferedWriter(FileWriter(file, true), 32 * 1024)
            sessionFile = file
            startedAt = SystemClock.elapsedRealtime()
            val t = HandlerThread("translation-trace").also { it.start() }
            thread = t
            val h = Handler(t.looper)
            handler = h
            h.postDelayed(flush, FLUSH_MS)
            lines.clear()
            queued.set(0)
            log("==== session start: ${file.absolutePath} ====")
            file
        } catch (e: Exception) {
            Log.w(TAG, "trace start failed: ${e.message ?: e.javaClass.simpleName}")
            writer = null
            sessionFile = null
            null
        }
    }

    fun currentFile(): File? = sessionFile

    fun stop() = synchronized(lock) { closeLocked() }

    fun log(message: String) {
        val line = "+" + (SystemClock.elapsedRealtime() - startedAt) + "ms " + message
        Log.i(TAG, line)
        if (sessionFile == null) return
        lines.add(line)
        if (queued.incrementAndGet() > MAX_QUEUED_LINES) {
            lines.poll()
            queued.decrementAndGet()
        }
    }

    private fun closeLocked() {
        handler?.removeCallbacksAndMessages(null)
        handler = null
        drainLocked()
        try {
            writer?.flush()
            writer?.close()
        } catch (_: Exception) {
        }
        writer = null
        thread?.quitSafely()
        thread = null
        sessionFile = null
    }

    private val flush = object : Runnable {
        override fun run() {
            synchronized(lock) { drainLocked() }
            handler?.postDelayed(this, FLUSH_MS)
        }
    }

    private fun drainLocked() {
        val w = writer ?: run {
            lines.clear()
            queued.set(0)
            return
        }
        try {
            var n = 0
            while (true) {
                val line = lines.poll() ?: break
                queued.decrementAndGet()
                w.write(line)
                w.newLine()
                n++
            }
            if (n > 0) w.flush()
        } catch (e: Exception) {
            Log.w(TAG, "trace write failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
