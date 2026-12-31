package com.example.bridge

import android.content.Context
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger

/**
 * Loopback TCP JSON Lines daemon bridge between MiniApp Runner and a persistent Termux Python daemon.
 *
 * Binds strictly to 127.0.0.1 on an ephemeral port and enforces fail-closed authentication using a
 * fresh 256-bit CSPRNG session token compared in constant time via [MessageDigest.isEqual].
 */
object TermuxDaemonBridge {
    private const val TAG = "TermuxDaemonBridge"
    private const val TOKEN_BYTES = 32
    private const val AUTH_TIMEOUT_MS = 5_000
    private const val MAX_AUTH_LINE_BYTES = 4_096
    const val MAX_LINE_BYTES = 256 * 1024
    private const val MAX_PENDING_HANDSHAKES = 4
    private const val PYTHON_EXECUTABLE = "/data/data/com.termux/files/usr/bin/python3"
    private const val DAEMON_WORK_DIR = "/data/data/com.termux/files/home"
    const val DAEMON_SCRIPT_PATH = "/data/data/com.termux/files/home/.miniapp_runner_daemon.py"

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _port = MutableStateFlow(0)
    val port: StateFlow<Int> = _port.asStateFlow()

    private val _lastLog = MutableStateFlow("Stopped")
    val lastLog: StateFlow<String> = _lastLog.asStateFlow()

    private val _lastError = MutableStateFlow("")
    val lastError: StateFlow<String> = _lastError.asStateFlow()

    @Volatile
    var onEvent: ((String) -> Unit)? = null

    private val eventListeners = CopyOnWriteArraySet<(String) -> Unit>()

    private val lock = Any()
    private val writeLock = Any()
    private val generation = AtomicInteger(0)
    private val connectionSeq = AtomicInteger(0)
    private val activeConnId = AtomicInteger(0)
    private val pendingHandshakes = AtomicInteger(0)
    private val secureRandom = SecureRandom()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var sessionToken: String? = null
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var clientSocket: Socket? = null

    fun addEventListener(listener: (String) -> Unit) {
        eventListeners.add(listener)
    }

    fun removeEventListener(listener: (String) -> Unit) {
        eventListeners.remove(listener)
    }

    fun statusJsonObject(ok: Boolean? = null): JSONObject {
        return JSONObject().apply {
            if (ok != null) put("ok", ok)
            put("running", _isRunning.value)
            put("connected", _isConnected.value)
            put("host", "127.0.0.1")
            put("port", _port.value)
            put("lastError", sanitizeForLog(_lastError.value))
        }
    }

    fun statusJson(): String = statusJsonObject().toString()

    fun start(@Suppress("UNUSED_PARAMETER") context: Context): JSONObject {
        synchronized(lock) {
            if (_isRunning.value && serverSocket != null && _port.value > 0) {
                return statusJsonObject(ok = true)
            }
            val runId = generation.incrementAndGet()
            val socket = try {
                ServerSocket(0, MAX_PENDING_HANDSHAKES, InetAddress.getByName("127.0.0.1"))
            } catch (e: IOException) {
                recordError("Bind failed", e)
                return statusJsonObject(ok = false)
            } catch (e: SecurityException) {
                recordError("Bind denied", e)
                return statusJsonObject(ok = false)
            }

            val token = generateHexToken()
            sessionToken = token
            serverSocket = socket
            val boundPort = socket.localPort
            _port.value = boundPort
            _isRunning.value = true
            _isConnected.value = false
            _lastError.value = ""
            _lastLog.value = "Listening on 127.0.0.1:$boundPort"
            Log.i(TAG, "Listening on 127.0.0.1:$boundPort")

            val thread = Thread({
                acceptLoop(runId, socket)
            }, "TermuxDaemonBridge-Accept").apply {
                isDaemon = true
            }
            acceptThread = thread
            thread.start()

            return statusJsonObject(ok = true)
        }
    }

    fun launchDaemon(context: Context): JSONObject {
        val appContext = context.applicationContext
        val startStatus = start(appContext)
        if (!startStatus.optBoolean("ok", false)) {
            return startStatus
        }

        val currentRunId: Int
        val currentPort: Int
        val currentToken: String?
        val alreadyConnected: Boolean
        synchronized(lock) {
            currentRunId = generation.get()
            currentPort = _port.value
            currentToken = sessionToken
            alreadyConnected = _isConnected.value
        }

        if (alreadyConnected) {
            return statusJsonObject(ok = true)
        }
        if (currentPort <= 0 || currentToken.isNullOrEmpty()) {
            setError("Loopback daemon bridge is not initialized.")
            return statusJsonObject(ok = false)
        }

        if (!TermuxBridge.isTermuxInstalled(appContext)) {
            val msg = "Listening on 127.0.0.1:$currentPort • Termux not installed"
            _lastError.value = msg
            _lastLog.value = msg
            return statusJsonObject(ok = false)
        }
        if (!TermuxBridge.isPermissionGranted(appContext)) {
            val msg = "Listening on 127.0.0.1:$currentPort • Termux RUN_COMMAND permission missing"
            _lastError.value = msg
            _lastLog.value = msg
            return statusJsonObject(ok = false)
        }

        val launchArgs = arrayOf(
            DAEMON_SCRIPT_PATH,
            "--port",
            currentPort.toString(),
            "--token",
            currentToken
        )
        _lastError.value = ""
        _lastLog.value = "Launching daemon for 127.0.0.1:$currentPort"

        TermuxBridge.executeSilent(
            context = appContext,
            executable = PYTHON_EXECUTABLE,
            arguments = launchArgs,
            workDir = DAEMON_WORK_DIR,
            callbackName = null,
            ownerToken = this,
            redactArgsInLog = true,
            onResult = { _, resultJson ->
                if (generation.get() == currentRunId) {
                    handleLaunchResult(resultJson)
                }
            }
        )

        return statusJsonObject(ok = true)
    }

    fun stop(): JSONObject {
        val serverToClose: ServerSocket?
        val clientToClose: Socket?
        val threadToInterrupt: Thread?
        synchronized(lock) {
            generation.incrementAndGet()
            activeConnId.set(0)
            sessionToken = null
            serverToClose = serverSocket
            clientToClose = clientSocket
            threadToInterrupt = acceptThread
            serverSocket = null
            clientSocket = null
            acceptThread = null
            _isRunning.value = false
            _isConnected.value = false
            _port.value = 0
            _lastError.value = ""
            _lastLog.value = "Stopped"
        }

        closeQuietly(clientToClose)
        closeQuietly(serverToClose)
        threadToInterrupt?.interrupt()
        return statusJsonObject(ok = true)
    }

    fun sendJson(rawJson: String): Boolean {
        return sendJsonWithResult(rawJson).first
    }

    fun sendJsonWithResult(rawJson: String): Pair<Boolean, String?> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return false to "Payload cannot be empty."
        }
        if (trimmed.indexOf('\n') >= 0 || trimmed.indexOf('\r') >= 0) {
            return false to "Payload must be a single-line JSON string."
        }
        val payloadBytes = (trimmed + "\n").toByteArray(Charsets.UTF_8)
        if (payloadBytes.size > MAX_LINE_BYTES + 1) {
            return false to "Payload exceeds maximum line size (${MAX_LINE_BYTES / 1024} KB)."
        }

        val currentSocket = synchronized(lock) {
            if (!_isConnected.value) null else clientSocket
        } ?: return false to "Daemon is not connected."

        if (Looper.myLooper() == Looper.getMainLooper()) {
            ioScope.launch {
                writePayload(currentSocket, payloadBytes)
            }
            return true to null
        }

        return runBlocking(Dispatchers.IO) {
            writePayload(currentSocket, payloadBytes)
        }
    }

    private fun writePayload(target: Socket, payloadBytes: ByteArray): Pair<Boolean, String?> {
        return synchronized(writeLock) {
            try {
                if (target.isClosed || !target.isConnected) {
                    return@synchronized false to "Daemon socket is closed."
                }
                val out = target.getOutputStream()
                out.write(payloadBytes)
                out.flush()
                true to null
            } catch (e: IOException) {
                recordError("Write failed", e)
                closeQuietly(target)
                false to sanitizeForLog(e.message ?: "Write failed")
            }
        }
    }

    private fun acceptLoop(runId: Int, socket: ServerSocket) {
        try {
            while (generation.get() == runId) {
                val incoming = try {
                    socket.accept()
                } catch (e: IOException) {
                    if (generation.get() == runId) {
                        recordError("Accept failed", e)
                    }
                    break
                } catch (e: SecurityException) {
                    if (generation.get() == runId) {
                        recordError("Accept denied", e)
                    }
                    break
                }

                if (pendingHandshakes.incrementAndGet() > MAX_PENDING_HANDSHAKES) {
                    pendingHandshakes.decrementAndGet()
                    closeQuietly(incoming)
                    continue
                }

                Thread({
                    handleClient(runId, incoming)
                }, "TermuxDaemonBridge-Client").apply {
                    isDaemon = true
                    start()
                }
            }
        } finally {
            closeQuietly(socket)
            val oldClient: Socket?
            synchronized(lock) {
                if (generation.get() == runId) {
                    oldClient = clientSocket
                    clientSocket = null
                    serverSocket = null
                    acceptThread = null
                    sessionToken = null
                    activeConnId.set(0)
                    _isRunning.value = false
                    _isConnected.value = false
                    _port.value = 0
                } else {
                    oldClient = null
                }
            }
            closeQuietly(oldClient)
        }
    }

    private fun handleClient(runId: Int, socket: Socket) {
        var handshakeReleased = false
        var connId = 0
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = AUTH_TIMEOUT_MS
            val authLine = readBoundedLine(socket.getInputStream(), MAX_AUTH_LINE_BYTES)
            if (authLine.isNullOrEmpty() || !verifyAuthLine(runId, authLine)) {
                if (generation.get() == runId) {
                    val msg = "Rejected unauthenticated loopback client"
                    Log.w(TAG, msg)
                    _lastError.value = msg
                    _lastLog.value = msg
                }
                closeQuietly(socket)
                return
            }

            // Authentication succeeded: clear read timeout and promote as the single active daemon.
            socket.soTimeout = 0
            connId = connectionSeq.incrementAndGet()
            val previousClient: Socket?
            synchronized(lock) {
                if (generation.get() != runId) {
                    closeQuietly(socket)
                    return
                }
                previousClient = clientSocket
                clientSocket = socket
                activeConnId.set(connId)
                _isConnected.value = true
                _lastError.value = ""
                _lastLog.value = "Connected • 127.0.0.1:${_port.value}"
            }
            closeQuietly(previousClient)
            pendingHandshakes.decrementAndGet()
            handshakeReleased = true

            Log.i(TAG, "Daemon authenticated on 127.0.0.1:${_port.value}")
            readEventLoop(runId, connId, socket)
        } catch (e: IOException) {
            if (generation.get() == runId && (connId == 0 || activeConnId.get() == connId)) {
                if (connId == 0) {
                    val msg = "Auth failed: ${e::class.java.simpleName}"
                    Log.w(TAG, msg)
                    _lastError.value = msg
                    _lastLog.value = msg
                } else {
                    recordError("Daemon disconnected", e)
                }
            }
        } finally {
            if (!handshakeReleased) {
                pendingHandshakes.decrementAndGet()
            }
            closeQuietly(socket)
            if (connId != 0) {
                synchronized(lock) {
                    if (generation.get() == runId && activeConnId.get() == connId && clientSocket === socket) {
                        clientSocket = null
                        activeConnId.set(0)
                        _isConnected.value = false
                        if (_isRunning.value && _lastError.value.isEmpty()) {
                            _lastLog.value = "Listening on 127.0.0.1:${_port.value} (disconnected)"
                        }
                    }
                }
            }
        }
    }

    private fun verifyAuthLine(runId: Int, rawLine: String): Boolean {
        val expectedToken = synchronized(lock) {
            if (generation.get() != runId) null else sessionToken
        } ?: return false

        return try {
            val obj = JSONObject(rawLine)
            if (obj.optString("type") != "auth") return false
            val providedToken = obj.optString("token")
            if (providedToken.isEmpty()) return false
            MessageDigest.isEqual(
                providedToken.toByteArray(Charsets.UTF_8),
                expectedToken.toByteArray(Charsets.UTF_8)
            )
        } catch (_: Exception) {
            false
        }
    }

    private fun readEventLoop(runId: Int, connId: Int, socket: Socket) {
        val input = socket.getInputStream()
        while (generation.get() == runId && activeConnId.get() == connId) {
            val line = readBoundedLine(input, MAX_LINE_BYTES) ?: break
            if (line.isBlank()) continue
            dispatchEvent(line)
        }
    }

    private fun dispatchEvent(rawLine: String) {
        val callback = onEvent
        if (callback != null) {
            try {
                callback(rawLine)
            } catch (e: Exception) {
                Log.w(TAG, "Daemon onEvent listener failed", e)
            }
        }
        for (listener in eventListeners) {
            try {
                listener(rawLine)
            } catch (e: Exception) {
                Log.w(TAG, "Daemon event listener failed", e)
            }
        }
    }

    private fun handleLaunchResult(resultJson: String) {
        if (_isConnected.value) return
        try {
            val obj = JSONObject(resultJson)
            val exitCode = obj.optInt("exitCode", 0)
            val errCode = obj.optInt("errCode", 0)
            val error = obj.optString("error").trim()
            val stderr = obj.optString("stderr").trim()
            if (!obj.optBoolean("success", true) || exitCode != 0 || errCode != 0 || error.isNotEmpty()) {
                val detail = when {
                    error.isNotEmpty() -> error
                    stderr.isNotEmpty() -> stderr.lineSequence().firstOrNull().orEmpty()
                    else -> "exitCode=$exitCode errCode=$errCode"
                }
                setError("Daemon exited: ${detail.take(180)}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed parsing daemon launch result", e)
        }
    }

    private fun readBoundedLine(input: java.io.InputStream, maxBytes: Int): String? {
        val buffer = ByteArrayOutputStream()
        var sawAnyByte = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (!sawAnyByte) null else buffer.toString(Charsets.UTF_8.name())
            }
            sawAnyByte = true
            if (b == '\n'.code) {
                return buffer.toString(Charsets.UTF_8.name())
            }
            if (b != '\r'.code) {
                if (buffer.size() >= maxBytes) {
                    throw IOException("Line exceeds max size ($maxBytes bytes)")
                }
                buffer.write(b)
            }
        }
    }

    private fun generateHexToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        val hex = StringBuilder(TOKEN_BYTES * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            hex.append(HEX_CHARS[v ushr 4])
            hex.append(HEX_CHARS[v and 0x0f])
        }
        return hex.toString()
    }

    private fun setError(rawMessage: String) {
        val safe = sanitizeForLog(rawMessage)
        Log.w(TAG, safe)
        _lastError.value = safe
        _lastLog.value = safe
    }

    private fun recordError(prefix: String, error: Throwable) {
        val detail = error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName
        setError("$prefix: ${error::class.java.simpleName}: $detail")
    }

    private fun sanitizeForLog(text: String): String {
        val token = sessionToken
        return if (!token.isNullOrEmpty() && text.contains(token)) {
            text.replace(token, "[REDACTED]")
        } else {
            text
        }
    }

    private fun closeQuietly(socket: Socket?) {
        try {
            socket?.close()
        } catch (_: IOException) {
        }
    }

    private fun closeQuietly(socket: ServerSocket?) {
        try {
            socket?.close()
        } catch (_: IOException) {
        }
    }

    private const val HEX_CHARS = "0123456789abcdef"
}
