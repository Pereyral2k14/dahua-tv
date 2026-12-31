package com.dahuatv.viewer.network

import com.dahuatv.viewer.data.DvrConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

sealed class ConnectionTestResult {
    data class Success(val message: String) : ConnectionTestResult()
    data class AuthError(val message: String) : ConnectionTestResult()
    data class NetworkError(val message: String) : ConnectionTestResult()
}

/**
 * Lightweight LAN-only client for Dahua XVRs (tested with DH-XVR5108H-I2 Safe Baseline V2.1):
 * 1. Verifies RTSP reachability and Digest credentials directly over port 554.
 * 2. Optionally fetches configured channel titles via Dahua HTTP CGI Digest Auth.
 */
object DahuaLanClient {

    suspend fun testRtspConnection(config: DvrConfig): ConnectionTestResult =
        withContext(Dispatchers.IO) {
            val host = config.host.trim()
            if (host.isBlank()) {
                return@withContext ConnectionTestResult.NetworkError("Ingresá la dirección IP local del DVR.")
            }

            val rtspUri = config.buildRtspPath(channel = 1, mainStream = false)
            var socket: Socket? = null
            try {
                socket = Socket()
                socket.connect(InetSocketAddress(host, config.rtspPort), 3500)
                socket.soTimeout = 3500

                val writer = OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))

                // Step 1: Send DESCRIBE without auth to obtain Digest challenge
                val firstRequest = buildString {
                    append("DESCRIBE $rtspUri RTSP/1.0\r\n")
                    append("CSeq: 1\r\n")
                    append("Accept: application/sdp\r\n")
                    append("User-Agent: DahuaTV/1.0\r\n")
                    append("\r\n")
                }
                writer.write(firstRequest)
                writer.flush()

                val firstResponse = readRtspHeaders(reader)
                val firstStatus = parseStatusCode(firstResponse.statusLine)

                if (firstStatus == 200) {
                    return@withContext ConnectionTestResult.Success(
                        "Conectado correctamente a $host:${config.rtspPort}"
                    )
                }

                if (firstStatus == 401) {
                    val wwwAuth = firstResponse.headers["www-authenticate"].orEmpty()
                    val authHeader = buildAuthorizationHeader(
                        challenge = wwwAuth,
                        method = "DESCRIBE",
                        uri = rtspUri,
                        username = config.username.trim(),
                        password = config.password
                    ) ?: return@withContext ConnectionTestResult.AuthError(
                        "DVR detectado en $host:${config.rtspPort}, pero el método de autenticación no fue reconocido."
                    )

                    val secondRequest = buildString {
                        append("DESCRIBE $rtspUri RTSP/1.0\r\n")
                        append("CSeq: 2\r\n")
                        append("Accept: application/sdp\r\n")
                        append("Authorization: $authHeader\r\n")
                        append("User-Agent: DahuaTV/1.0\r\n")
                        append("\r\n")
                    }
                    writer.write(secondRequest)
                    writer.flush()

                    val secondResponse = readRtspHeaders(reader)
                    val secondStatus = parseStatusCode(secondResponse.statusLine)

                    return@withContext when (secondStatus) {
                        200 -> ConnectionTestResult.Success(
                            "¡Conexión exitosa! Credenciales verificadas en $host:${config.rtspPort}"
                        )
                        401 -> ConnectionTestResult.AuthError(
                            "DVR encontrado en $host, pero usuario o contraseña incorrectos."
                        )
                        404 -> ConnectionTestResult.Success(
                            "DVR conectado y autenticado ($host:${config.rtspPort}). Verificá que la cámara 1 esté conectada."
                        )
                        else -> ConnectionTestResult.Success(
                            "DVR responde en $host:${config.rtspPort} (código RTSP $secondStatus)."
                        )
                    }
                }

                if (firstStatus > 0) {
                    ConnectionTestResult.Success("DVR detectado en $host:${config.rtspPort} (RTSP $firstStatus).")
                } else {
                    ConnectionTestResult.NetworkError(
                        "El dispositivo en $host:${config.rtspPort} no respondió con protocolo RTSP."
                    )
                }
            } catch (e: Exception) {
                ConnectionTestResult.NetworkError(
                    "No se pudo conectar a $host:${config.rtspPort}. Verificá la IP y que el TV Box esté en la misma red local."
                )
            } finally {
                runCatching { socket?.close() }
            }
        }

    /**
     * Fetches channel titles configured in the Dahua DVR (e.g., "Entrada", "Patio").
     * Returns empty map silently if HTTP port is unreachable or disabled.
     */
    suspend fun fetchChannelTitles(config: DvrConfig): Map<Int, String> =
        withContext(Dispatchers.IO) {
            if (!config.isConfigured) return@withContext emptyMap()
            val path = "/cgi-bin/configManager.cgi?action=getConfig&name=ChannelTitle"
            val urlStr = "http://${config.host.trim()}:${config.httpPort}$path"

            try {
                // First request to get Digest challenge
                val conn1 = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2500
                    readTimeout = 2500
                }
                val code1 = conn1.responseCode
                val body = if (code1 == 200) {
                    conn1.inputStream.bufferedReader().use { it.readText() }
                } else if (code1 == 401) {
                    val challenge = conn1.getHeaderField("WWW-Authenticate").orEmpty()
                    conn1.disconnect()

                    val authHeader = buildAuthorizationHeader(
                        challenge = challenge,
                        method = "GET",
                        uri = path,
                        username = config.username.trim(),
                        password = config.password
                    ) ?: return@withContext emptyMap()

                    val conn2 = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 2500
                        readTimeout = 2500
                        setRequestProperty("Authorization", authHeader)
                    }
                    val result = if (conn2.responseCode == 200) {
                        conn2.inputStream.bufferedReader().use { it.readText() }
                    } else {
                        ""
                    }
                    conn2.disconnect()
                    result
                } else {
                    conn1.disconnect()
                    ""
                }

                parseChannelTitles(body)
            } catch (_: Exception) {
                emptyMap()
            }
        }

    private fun parseChannelTitles(body: String): Map<Int, String> {
        if (body.isBlank()) return emptyMap()
        val result = mutableMapOf<Int, String>()
        val regex = Regex("""table\.ChannelTitle\[(\d+)\]\.Name=(.*)""")
        body.lineSequence().forEach { line ->
            val match = regex.find(line.trim()) ?: return@forEach
            val zeroBasedIndex = match.groupValues[1].toIntOrNull() ?: return@forEach
            val title = match.groupValues[2].trim()
            if (title.isNotBlank()) {
                result[zeroBasedIndex + 1] = title
            }
        }
        return result
    }

    private data class RtspHeaderBlock(
        val statusLine: String,
        val headers: Map<String, String>
    )

    private fun readRtspHeaders(reader: BufferedReader): RtspHeaderBlock {
        val statusLine = reader.readLine().orEmpty()
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) break
            val idx = line.indexOf(':')
            if (idx > 0) {
                val key = line.substring(0, idx).trim().lowercase()
                val value = line.substring(idx + 1).trim()
                // Prefer Digest challenge if multiple WWW-Authenticate headers are returned
                if (key == "www-authenticate" && headers.containsKey(key)) {
                    if (value.startsWith("Digest", ignoreCase = true)) {
                        headers[key] = value
                    }
                } else {
                    headers[key] = value
                }
            }
        }
        return RtspHeaderBlock(statusLine, headers)
    }

    private fun parseStatusCode(statusLine: String): Int {
        val parts = statusLine.trim().split(Regex("\\s+"))
        return if (parts.size >= 2) parts[1].toIntOrNull() ?: -1 else -1
    }

    private fun buildAuthorizationHeader(
        challenge: String,
        method: String,
        uri: String,
        username: String,
        password: String
    ): String? {
        if (challenge.startsWith("Digest", ignoreCase = true)) {
            val params = parseDigestParams(challenge)
            val realm = params["realm"] ?: return null
            val nonce = params["nonce"] ?: return null
            val qopRaw = params["qop"]
            val opaque = params["opaque"]

            val ha1 = md5("$username:$realm:$password")
            val ha2 = md5("$method:$uri")

            return if (qopRaw != null && qopRaw.contains("auth")) {
                val qop = "auth"
                val nc = "00000001"
                val cnonce = UUID.randomUUID().toString().replace("-", "").take(16)
                val response = md5("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
                buildString {
                    append("Digest username=\"$username\", realm=\"$realm\", nonce=\"$nonce\", ")
                    append("uri=\"$uri\", qop=$qop, nc=$nc, cnonce=\"$cnonce\", response=\"$response\"")
                    if (!opaque.isNullOrBlank()) append(", opaque=\"$opaque\"")
                }
            } else {
                val response = md5("$ha1:$nonce:$ha2")
                buildString {
                    append("Digest username=\"$username\", realm=\"$realm\", nonce=\"$nonce\", ")
                    append("uri=\"$uri\", response=\"$response\"")
                    if (!opaque.isNullOrBlank()) append(", opaque=\"$opaque\"")
                }
            }
        } else if (challenge.startsWith("Basic", ignoreCase = true)) {
            val token = android.util.Base64.encodeToString(
                "$username:$password".toByteArray(Charsets.UTF_8),
                android.util.Base64.NO_WRAP
            )
            return "Basic $token"
        }
        return null
    }

    private fun parseDigestParams(challenge: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val body = challenge.substringAfter(" ", "")
        val regex = Regex("""(\w+)=(?:"([^"]*)"|([^,\s]+))""")
        regex.findAll(body).forEach { match ->
            val key = match.groupValues[1].lowercase()
            val value = match.groupValues[2].ifEmpty { match.groupValues[3] }
            result[key] = value
        }
        return result
    }

    private fun md5(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
