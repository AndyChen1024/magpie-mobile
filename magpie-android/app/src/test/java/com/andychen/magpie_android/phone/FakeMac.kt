package com.andychen.magpie_android.phone

import com.southernstorm.noise.protocol.HandshakeState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A relay and Mac in one local WebSocket server. It runs the responder side of
 * the protected handshake with a fixed static key and accepts any device.
 */
internal class FakeMac : Closeable {
    private val server = MockWebServer()
    private val privateKey = ByteArray(32)
    private val publicKey = ByteArray(32)

    /** Every request the Mac decrypted, across all connections, in arrival order. */
    val received = CopyOnWriteArrayList<JsonObject>()

    /** Answers everything except the handshake and `device.auth`. */
    @Volatile var onRequest: (Connection, JsonObject) -> Unit = { _, _ -> }

    init {
        val keys = HandshakeState(PATTERN, HandshakeState.RESPONDER)
        keys.localKeyPair.generateKeyPair()
        keys.localKeyPair.getPrivateKey(privateKey, 0)
        keys.localKeyPair.getPublicKey(publicKey, 0)
        keys.destroy()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().withWebSocketUpgrade(Connection())
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    val offer: PhoneOffer
        get() = PhoneOffer.parse(buildJsonObject {
            put("v", 2)
            put("serverId", SERVER_ID)
            put("minimumSecurityMode", "protected")
            put("daemonPublicKeyB64", standardBase64(publicKey))
            put("relay", buildJsonObject {
                put("endpoint", "127.0.0.1:${server.port}")
                put("useTls", false)
            })
        })

    fun count(type: String): Int = received.count { it.string("type") == type }

    override fun close() = server.shutdown()

    inner class Connection : WebSocketListener() {
        private lateinit var socket: WebSocket
        private var channel: PaseoProtectedChannel? = null
        private var aborted = false

        override fun onOpen(webSocket: WebSocket, response: Response) {
            socket = webSocket
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val secure = channel
            if (secure == null) {
                channel = accept(webSocket, text)
                send(buildJsonObject {
                    put("type", "challenge")
                    put("serverId", SERVER_ID)
                    put("nonce", base64Url(ByteArray(32) { 0x21 }))
                })
                return
            }
            if (text.startsWith("{")) return
            val request = parseObject(secure.decode(text))
            received += request
            if (request.string("type") == "device.auth") {
                val key = decodeBase64Url(request.string("publicKey"), 32)
                reply(request, buildJsonObject { put("deviceId", base64Url(MessageDigest.getInstance("SHA-256").digest(key))) })
            } else {
                onRequest(this, request)
                // A failing reader makes the server drop the socket without a close frame.
                if (aborted) throw IOException("simulated connection loss")
            }
        }

        private fun accept(webSocket: WebSocket, text: String): PaseoProtectedChannel {
            val hello = Base64.getDecoder().decode(parseObject(text).obj("protected").string("message"))
            val noise = HandshakeState(PATTERN, HandshakeState.RESPONDER)
            val prologue = "paseo-relay-e2ee/1".encodeToByteArray()
            noise.setPrologue(prologue, 0, prologue.size)
            noise.localKeyPair.setPrivateKey(privateKey, 0)
            noise.start()
            val parameters = ByteArray(2)
            check(noise.readMessage(hello, 0, hello.size, parameters, 0) == parameters.size)
            val response = ByteArray(50)
            check(noise.writeMessage(response, 0, parameters, 0, parameters.size) == response.size)
            webSocket.send(buildJsonObject {
                put("type", "e2ee_ready")
                put("protected", buildJsonObject {
                    put("v", 1)
                    put("message", standardBase64(response))
                })
            }.toString())
            return PaseoProtectedChannel(noise.split())
        }

        @Synchronized
        fun send(message: JsonObject) {
            val record = checkNotNull(channel).encode(JsonObject(message + ("v" to JsonPrimitive(1))).toString())
            socket.send(record)
        }

        fun reply(request: JsonObject, fields: JsonObject) = send(
            JsonObject(fields + mapOf("type" to JsonPrimitive("result"), "id" to request.getValue("id")))
        )

        fun event(operationId: String, seq: Int, fields: JsonObject) = send(JsonObject(fields + mapOf(
            "type" to JsonPrimitive("event"), "event" to JsonPrimitive("codex.turn"),
            "operationId" to JsonPrimitive(operationId), "epoch" to JsonPrimitive("e1"), "seq" to JsonPrimitive(seq)
        )))

        /** The relay closes this connection in the normal way. */
        fun close() {
            socket.close(1001, null)
        }

        /** Call while handling a request: the connection then dies without a close handshake. */
        fun abort() {
            aborted = true
        }
    }

    companion object {
        const val SERVER_ID = "fixture-mac"
        private const val PATTERN = "Noise_NK_25519_ChaChaPoly_SHA256"
    }
}
