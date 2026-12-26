package com.example.bridge

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArraySet

object ShizukuBridge {
    private const val TAG = "ShizukuBridge"
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    const val SHIZUKU_REQUEST_CODE = 8001

    private val stateListeners = CopyOnWriteArraySet<() -> Unit>()
    private val permissionCallbacks = CopyOnWriteArraySet<(Int, Int) -> Unit>()
    private var listenersInitialized = false

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        Log.d(TAG, "Shizuku binder received")
        notifyStateChanged()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        Log.d(TAG, "Shizuku binder dead")
        notifyStateChanged()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            Log.d(TAG, "Shizuku permission result: requestCode=$requestCode, grantResult=$grantResult")
            notifyStateChanged()
            for (cb in permissionCallbacks) {
                try {
                    cb(requestCode, grantResult)
                } catch (e: Throwable) {
                    Log.w(TAG, "Error in permission callback", e)
                }
            }
            permissionCallbacks.clear()
        }

    @Synchronized
    fun initListeners(context: Context? = null) {
        if (!listenersInitialized) {
            try {
                Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
                Shizuku.addRequestPermissionResultListener(permissionResultListener)
                listenersInitialized = true
            } catch (e: Throwable) {
                Log.w(TAG, "Failed to register Shizuku listeners", e)
            }
        }
        if (context != null && !isShizukuAvailable()) {
            requestBinderRefresh(context)
        }
    }

    fun requestBinderRefresh(context: Context) {
        try {
            ShizukuProvider.requestBinderForNonProviderProcess(context.applicationContext)
        } catch (e: Throwable) {
            Log.d(TAG, "requestBinderForNonProviderProcess skipped: ${e.message}")
        }
    }

    fun addStateListener(listener: () -> Unit) {
        stateListeners.add(listener)
    }

    fun removeStateListener(listener: () -> Unit) {
        stateListeners.remove(listener)
    }

    private fun notifyStateChanged() {
        for (listener in stateListeners) {
            try {
                listener()
            } catch (e: Throwable) {
                Log.w(TAG, "Error notifying Shizuku state listener", e)
            }
        }
    }

    fun isShizukuInstalled(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    SHIZUKU_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun isShizukuAvailable(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (e: Throwable) {
            false
        }
    }

    fun isPermissionGranted(): Boolean {
        return try {
            if (!isShizukuAvailable()) return false
            if (Shizuku.isPreV11()) {
                false
            } else {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }
        } catch (e: Throwable) {
            false
        }
    }

    fun requestPermission(onResult: ((Int, Int) -> Unit)? = null) {
        try {
            initListeners()
            if (!isShizukuAvailable()) {
                onResult?.invoke(SHIZUKU_REQUEST_CODE, PackageManager.PERMISSION_DENIED)
                return
            }
            if (isPermissionGranted()) {
                onResult?.invoke(SHIZUKU_REQUEST_CODE, PackageManager.PERMISSION_GRANTED)
                notifyStateChanged()
                return
            }
            if (onResult != null) {
                permissionCallbacks.add(onResult)
            }
            Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
        } catch (e: Throwable) {
            if (onResult != null) {
                permissionCallbacks.remove(onResult)
            }
            Log.e(TAG, "Failed to request Shizuku permission", e)
            onResult?.invoke(SHIZUKU_REQUEST_CODE, PackageManager.PERMISSION_DENIED)
        }
    }

    fun openShizukuApp(context: Context): Boolean {
        return try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            if (launchIntent != null) {
                launchIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                true
            } else {
                false
            }
        } catch (e: Exception) {
            false
        }
    }

    private val newProcessMethod: Method? by lazy {
        try {
            Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply {
                isAccessible = true
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Shizuku newProcess method reflection lookup failed", e)
            null
        }
    }

    private const val MAX_OUTPUT_CHARS = 2 * 1024 * 1024 // 2 MB cap per stream
    private const val STREAM_BUFFER_BYTES = 64 * 1024 // 64 KB buffer for large dumpsys output
    const val DEFAULT_TIMEOUT_MS = 60_000L
    const val MIN_TIMEOUT_MS = 1_000L
    const val MAX_TIMEOUT_MS = 300_000L
    const val DEFAULT_TAIL_LINES = 5_000
    const val MAX_TAIL_LINES = 20_000
    private const val DRAIN_TIMEOUT_MS = 1_500L

    private fun resolveTimeoutMs(timeoutMs: Long?): Long {
        return if (timeoutMs == null || timeoutMs <= 0L) {
            DEFAULT_TIMEOUT_MS
        } else {
            timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        }
    }

    private fun resolveTailLines(tailLines: Int): Int {
        return if (tailLines <= 0) {
            DEFAULT_TAIL_LINES
        } else {
            tailLines.coerceIn(1, MAX_TAIL_LINES)
        }
    }

    internal interface StreamCollector {
        fun consumeLine(line: String)
        fun snapshot(): String
        fun isTruncated(): Boolean
        fun matchedCount(): Long = 0L
        fun totalCount(): Long = 0L
    }

    internal class BoundedHeadCollector(
        private val maxChars: Int = MAX_OUTPUT_CHARS,
        private val appendMarker: Boolean = true
    ) : StreamCollector {
        private val sb = StringBuilder()
        private var truncated = false

        @Synchronized
        override fun consumeLine(line: String) {
            if (truncated) return
            if (sb.length + line.length + 1 <= maxChars) {
                sb.append(line).append('\n')
            } else {
                val remaining = (maxChars - sb.length).coerceAtLeast(0)
                if (remaining > 0) sb.append(line.take(remaining))
                if (appendMarker) sb.append("\n[output truncated]")
                truncated = true
            }
        }

        @Synchronized
        override fun snapshot(): String = sb.toString().trimEnd()

        @Synchronized
        override fun isTruncated(): Boolean = truncated
    }

    internal class TailFilterCollector(
        private val pattern: java.util.regex.Pattern?,
        private val maxLines: Int = DEFAULT_TAIL_LINES,
        private val maxChars: Int = MAX_OUTPUT_CHARS
    ) : StreamCollector {
        private val matcher = pattern?.matcher("")
        private val ring = ArrayDeque<String>(maxLines.coerceAtMost(1024))
        private var bufferedChars = 0
        private var truncated = false
        private var totalLines = 0L
        private var matchedLines = 0L

        @Synchronized
        override fun consumeLine(line: String) {
            totalLines++
            if (matcher != null) {
                matcher.reset(line)
                if (!matcher.find()) return
            }
            matchedLines++

            val stored = if (line.length > maxChars) {
                truncated = true
                line.substring(0, maxChars)
            } else {
                line
            }

            while (ring.size >= maxLines) {
                val evicted = ring.removeFirst()
                bufferedChars -= evicted.length + 1
                truncated = true
            }
            while (ring.isNotEmpty() && bufferedChars + stored.length + 1 > maxChars) {
                val evicted = ring.removeFirst()
                bufferedChars -= evicted.length + 1
                truncated = true
            }

            ring.addLast(stored)
            bufferedChars += stored.length + 1
        }

        @Synchronized
        override fun snapshot(): String {
            if (ring.isEmpty()) return ""
            val sb = StringBuilder(bufferedChars.coerceAtLeast(0))
            for ((index, line) in ring.withIndex()) {
                if (index > 0) sb.append('\n')
                sb.append(line)
            }
            return sb.toString()
        }

        @Synchronized
        override fun isTruncated(): Boolean = truncated

        @Synchronized
        override fun matchedCount(): Long = matchedLines

        @Synchronized
        override fun totalCount(): Long = totalLines
    }

    private fun readStreamLines(stream: InputStream, collector: StreamCollector) {
        val maxLineChars = 256 * 1024 // Guard against unbounded single-line OOM before collector truncation
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8), STREAM_BUFFER_BYTES).use { reader ->
            val sb = StringBuilder(256)
            val buf = CharArray(4096)
            var overflowed = false
            while (true) {
                val read = reader.read(buf)
                if (read < 0) break
                for (i in 0 until read) {
                    val ch = buf[i]
                    if (ch == '\n') {
                        collector.consumeLine(sb.toString())
                        sb.setLength(0)
                        overflowed = false
                    } else if (ch != '\r' && !overflowed) {
                        if (sb.length < maxLineChars) {
                            sb.append(ch)
                        } else {
                            overflowed = true
                        }
                    }
                }
            }
            if (sb.isNotEmpty()) {
                collector.consumeLine(sb.toString())
            }
        }
    }

    private fun buildErrorJson(
        error: String,
        durationMs: Long,
        includeFilterCounts: Boolean = false
    ): String {
        return JSONObject().apply {
            put("success", false)
            put("exitCode", -1)
            put("stdout", "")
            put("stderr", "")
            put("timedOut", false)
            put("truncated", false)
            put("durationMs", durationMs)
            if (includeFilterCounts) {
                put("matchedLines", 0L)
                put("totalLines", 0L)
            }
            put("error", error)
        }.toString()
    }

    private fun formatTimeoutLabel(timeoutMs: Long): String {
        return if (timeoutMs % 1000L == 0L) "${timeoutMs / 1000L}s" else "${timeoutMs}ms"
    }

    internal suspend fun runProcessWithCollectors(
        proc: Process,
        stdoutCollector: StreamCollector,
        stderrCollector: StreamCollector,
        timeoutMs: Long,
        includeFilterCounts: Boolean = false,
        startNanos: Long = System.nanoTime()
    ): String = withContext(Dispatchers.IO) {
        // Close stdin immediately so non-interactive commands waiting on EOF never stall.
        try { proc.outputStream.close() } catch (_: Exception) {}

        val done = java.util.concurrent.CountDownLatch(1)
        val outDone = java.util.concurrent.CountDownLatch(1)
        val errDone = java.util.concurrent.CountDownLatch(1)
        val exitCodeRef = java.util.concurrent.atomic.AtomicInteger(-1)
        val finishedRef = java.util.concurrent.atomic.AtomicBoolean(false)

        val outThread = Thread({
            try {
                readStreamLines(proc.inputStream, stdoutCollector)
            } catch (_: Exception) {
            } finally {
                outDone.countDown()
            }
        }, "Shizuku-Out").apply { isDaemon = true; start() }

        val errThread = Thread({
            try {
                readStreamLines(proc.errorStream, stderrCollector)
            } catch (_: Exception) {
            } finally {
                errDone.countDown()
            }
        }, "Shizuku-Err").apply { isDaemon = true; start() }

        val waitThread = Thread({
            try {
                val code = proc.waitFor()
                exitCodeRef.set(code)
                finishedRef.set(true)
            } catch (_: InterruptedException) {
            } finally {
                done.countDown()
            }
        }, "Shizuku-Wait").apply { isDaemon = true; start() }

        val finished = try {
            done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) && finishedRef.get()
        } catch (_: InterruptedException) {
            false
        }

        if (!finished) {
            try { proc.destroy() } catch (_: Exception) {}
            try { proc.inputStream.close() } catch (_: Exception) {}
            try { proc.errorStream.close() } catch (_: Exception) {}
            waitThread.interrupt()
            try { outDone.await(DRAIN_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Exception) {}
            try { errDone.await(DRAIN_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Exception) {}
            outThread.interrupt()
            errThread.interrupt()
        } else {
            try { outDone.await(DRAIN_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Exception) {}
            try { errDone.await(DRAIN_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Exception) {}
        }

        val exitCode = if (finished) exitCodeRef.get() else -1
        val timedOut = !finished
        val stdout = stdoutCollector.snapshot()
        val stderr = stderrCollector.snapshot()
        val truncated = stdoutCollector.isTruncated() || stderrCollector.isTruncated()
        val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)

        JSONObject().apply {
            put("success", !timedOut && exitCode == 0)
            put("exitCode", exitCode)
            put("stdout", stdout)
            put("stderr", stderr)
            put("timedOut", timedOut)
            put("truncated", truncated)
            put("durationMs", durationMs)
            if (includeFilterCounts) {
                put("matchedLines", stdoutCollector.matchedCount())
                put("totalLines", stdoutCollector.totalCount())
            }
            if (timedOut) {
                put("error", "Command timed out after ${formatTimeoutLabel(timeoutMs)}")
            }
        }.toString()
    }

    private suspend fun executeWithCollectors(
        command: String,
        timeoutMs: Long?,
        stdoutCollector: StreamCollector,
        includeFilterCounts: Boolean
    ): String = withContext(Dispatchers.IO) {
        val startNanos = System.nanoTime()
        if (!isShizukuAvailable()) {
            return@withContext buildErrorJson(
                error = "Shizuku service is not running or binder not connected.",
                durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L),
                includeFilterCounts = includeFilterCounts
            )
        }

        if (!isPermissionGranted()) {
            return@withContext buildErrorJson(
                error = "Shizuku permission not granted. Request permission first.",
                durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L),
                includeFilterCounts = includeFilterCounts
            )
        }

        val method = newProcessMethod
        if (method == null) {
            return@withContext buildErrorJson(
                error = "Shizuku process runner is unavailable in this environment.",
                durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L),
                includeFilterCounts = includeFilterCounts
            )
        }

        val effectiveTimeoutMs = resolveTimeoutMs(timeoutMs)
        var process: Process? = null
        try {
            process = method.invoke(
                null,
                arrayOf("sh", "-c", command),
                null,
                null
            ) as Process

            val stderrCollector = BoundedHeadCollector(maxChars = MAX_OUTPUT_CHARS, appendMarker = true)
            runProcessWithCollectors(
                proc = process,
                stdoutCollector = stdoutCollector,
                stderrCollector = stderrCollector,
                timeoutMs = effectiveTimeoutMs,
                includeFilterCounts = includeFilterCounts,
                startNanos = startNanos
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Error executing Shizuku command: $command", e)
            val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
            JSONObject().apply {
                put("success", false)
                put("exitCode", -1)
                put("stdout", "")
                put("stderr", e.stackTraceToString())
                put("timedOut", false)
                put("truncated", false)
                put("durationMs", durationMs)
                if (includeFilterCounts) {
                    put("matchedLines", 0L)
                    put("totalLines", 0L)
                }
                put("error", e.message ?: "Execution failed")
            }.toString()
        } finally {
            process?.let { proc ->
                try { proc.outputStream.close() } catch (_: Exception) {}
                try { proc.inputStream.close() } catch (_: Exception) {}
                try { proc.errorStream.close() } catch (_: Exception) {}
                try { proc.destroy() } catch (_: Exception) {}
            }
        }
    }

    suspend fun executeCommand(command: String, timeoutMs: Long? = null): String {
        return executeWithCollectors(
            command = command,
            timeoutMs = timeoutMs,
            stdoutCollector = BoundedHeadCollector(maxChars = MAX_OUTPUT_CHARS, appendMarker = true),
            includeFilterCounts = false
        )
    }

    suspend fun executeCommandFiltered(
        command: String,
        regex: String? = null,
        tailLines: Int = DEFAULT_TAIL_LINES,
        timeoutMs: Long? = null
    ): String {
        val startNanos = System.nanoTime()
        val compiledPattern = if (!regex.isNullOrEmpty()) {
            try {
                java.util.regex.Pattern.compile(regex)
            } catch (e: java.util.regex.PatternSyntaxException) {
                return buildErrorJson(
                    error = "Invalid regex pattern: ${e.message ?: regex}",
                    durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L),
                    includeFilterCounts = true
                )
            }
        } else {
            null
        }

        val collector = TailFilterCollector(
            pattern = compiledPattern,
            maxLines = resolveTailLines(tailLines),
            maxChars = MAX_OUTPUT_CHARS
        )
        return executeWithCollectors(
            command = command,
            timeoutMs = timeoutMs,
            stdoutCollector = collector,
            includeFilterCounts = true
        )
    }
}
