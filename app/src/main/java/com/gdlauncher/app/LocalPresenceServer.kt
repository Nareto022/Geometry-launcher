package com.gdlauncher.app

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

data class ModPresencePayload(
    val status: String,
    val level: String,
    val percent: Int,
    val practice: Boolean
)

class LocalPresenceServer(
    private val port: Int = DEFAULT_PORT,
    private val onPayloadReceived: (ModPresencePayload) -> Unit
) {

    companion object {
        private const val TAG = "LocalPresenceServer"
        const val DEFAULT_PORT = 24742
    }

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null

    fun start(scope: CoroutineScope) {
        stop()
        serverJob = scope.launch(Dispatchers.IO) {
            try {
                val socket = ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
                serverSocket = socket
                Log.d(TAG, "Servidor local escuchando en 127.0.0.1:$port")

                while (isActive && !socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    launch(Dispatchers.IO) {
                        handleClient(client)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error en servidor local de presencia", e)
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 3_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return

            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            if (requestLine.startsWith("POST") && contentLength in 1..8192) {
                val buffer = CharArray(contentLength)
                var totalRead = 0
                while (totalRead < contentLength) {
                    val read = reader.read(buffer, totalRead, contentLength - totalRead)
                    if (read == -1) break
                    totalRead += read
                }
                val body = String(buffer, 0, totalRead)
                parseAndDispatch(body)
            }

            val response = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK"
            socket.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
        }
    }

    private fun parseAndDispatch(body: String) {
        try {
            val json = JSONObject(body)
            val payload = ModPresencePayload(
                status = json.optString("status", "menu"),
                level = json.optString("level", ""),
                percent = json.optInt("percent", -1),
                practice = json.optBoolean("practice", false)
            )
            onPayloadReceived(payload)
        } catch (e: Exception) {
            Log.w(TAG, "JSON inválido recibido del mod: $body", e)
        }
    }

    fun stop() {
        serverJob?.cancel()
        serverJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }
}
