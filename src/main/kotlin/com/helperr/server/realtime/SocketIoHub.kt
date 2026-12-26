package com.helperr.server.realtime

import com.helperr.server.*
import com.helperr.server.db.Store
import com.helperr.server.domain.Geo
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.serialization.json.*
import org.bson.Document
import org.slf4j.LoggerFactory
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Minimal Socket.IO v5 / Engine.IO v4 server (websocket transport, default namespace) —
 * exactly the subset the mobile SocketIoClient speaks. Each socket gets a bounded outbound
 * queue so one slow client can never stall broadcasts to everyone else.
 */
class SocketIoHub(private val auth: AuthService, private val store: Store) {
    private val log = LoggerFactory.getLogger(SocketIoHub::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val random = SecureRandom()

    private class Client(val sid: String, val userId: String, val outbox: Channel<String>)

    /** userId → live sockets for that user (all their devices). */
    private val byUser = ConcurrentHashMap<String, MutableSet<Client>>()

    private fun newSid(): String = ByteArray(15).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    val connectionCount = AtomicLong()

    fun onlineUserIds(): List<String> = byUser.filterValues { it.isNotEmpty() }.keys.toList()

    fun isOnline(userId: String): Boolean = byUser[userId]?.isNotEmpty() == true

    private fun encodeEvent(event: String, data: JsonElement): String =
        "42" + JsonArray(listOf(JsonPrimitive(event), data)).toString()

    private fun Client.offer(frame: String) {
        // Drops (and disconnects) clients whose outbox is full rather than blocking the broadcaster.
        if (outbox.trySend(frame).isFailure) outbox.close()
    }

    fun emitToUser(userId: String?, event: String, data: JsonElement) {
        if (userId.isNullOrEmpty()) return
        val clients = byUser[userId] ?: return
        val frame = encodeEvent(event, data)
        clients.forEach { it.offer(frame) }
    }

    fun broadcastAll(event: String, data: JsonElement) {
        val frame = encodeEvent(event, data)
        byUser.values.forEach { set -> set.forEach { it.offer(frame) } }
    }

    fun broadcastUserUpdate(userId: String, patch: JsonObject = JsonObject(emptyMap())) {
        broadcastAll("user:updated", JsonObject(mapOf("userId" to JsonPrimitive(userId)) + patch))
    }

    /** Alerts online users whose radar radius covers a newly posted urgent task. */
    fun broadcastUrgentTaskRadar(task: JsonObject, poster: JsonObject?, taskLocation: Document?) {
        val urgency = task.str("urgency")
        if (urgency != "asap" && urgency != "today") return
        val posterId = task.str("posterId")
        scope.launch {
            try {
                val taskCoords = Geo.resolveCoordinates(taskLocation?.dbl("lat"), taskLocation?.dbl("lng"), taskLocation?.str("neighborhood"))
                val online = onlineUserIds()
                if (online.isEmpty()) return@launch
                val posterJson = poster?.let {
                    buildJsonObject {
                        put("id", it["id"] ?: JsonNull); put("name", it["name"] ?: JsonNull)
                        put("avatar", it["avatar"] ?: JsonNull); put("rating", it["rating"] ?: JsonNull)
                    }
                } ?: JsonNull
                for (u in store.radarCandidates(online, posterId, taskCoords.lat, taskCoords.lng)) {
                    if (u.boolOrNull("radarEnabled") == false) continue
                    val loc = u.doc("location")
                    val userCoords = Geo.resolveCoordinates(loc?.dbl("lat"), loc?.dbl("lng"), loc?.str("neighborhood"))
                    val km = Geo.haversineKm(taskCoords, userCoords)
                    val radius = u.int("radarRadius")?.takeIf { it != 0 } ?: 10
                    if (km <= radius) {
                        emitToUser(u.id(), "task:urgent_radar", buildJsonObject {
                            put("task", task)
                            put("poster", posterJson)
                            putNum("distanceKm", Geo.round1(km))
                            put("distanceLabel", Geo.formatDistanceLabel(km))
                        })
                    }
                }
            } catch (e: Exception) {
                log.error("Failed to broadcast urgent task radar", e)
            }
        }
    }

    suspend fun handle(session: DefaultWebSocketServerSession) {
        val sid = newSid()
        session.outgoing.send(Frame.Text("0" + buildJsonObject {
            put("sid", sid)
            put("upgrades", JsonArray(emptyList()))
            put("pingInterval", PING_INTERVAL_MS)
            put("pingTimeout", PING_TIMEOUT_MS)
            put("maxPayload", MAX_PAYLOAD)
        }))

        var client: Client? = null
        val outbox = Channel<String>(capacity = 256)
        val lastPong = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())

        val writer = session.launch {
            try {
                for (frame in outbox) session.outgoing.send(Frame.Text(frame))
            } catch (_: Exception) {
            }
            session.close(CloseReason(CloseReason.Codes.GOING_AWAY, "slow consumer"))
        }
        val pinger = session.launch {
            while (isActive) {
                delay(PING_INTERVAL_MS)
                if (System.currentTimeMillis() - lastPong.get() > PING_INTERVAL_MS + PING_TIMEOUT_MS) {
                    session.close(CloseReason(CloseReason.Codes.GOING_AWAY, "ping timeout"))
                    break
                }
                outbox.trySend("2")
            }
        }

        try {
            for (frame in session.incoming) {
                if (frame !is Frame.Text) continue
                val text = frame.readText()
                if (text.isEmpty() || text.length > MAX_PAYLOAD) continue
                when (text[0]) {
                    '3' -> lastPong.set(System.currentTimeMillis())
                    '2' -> outbox.trySend("3" + text.substring(1))
                    '1' -> break
                    '4' -> {
                        val payload = text.substring(1)
                        if (payload.isEmpty()) continue
                        when (payload[0]) {
                            '0' -> if (client == null) {
                                val userId = auth.verifyToken(parseToken(payload.substring(1)))
                                if (userId == null) {
                                    outbox.trySend("44" + buildJsonObject { put("message", "Authentication required") })
                                } else {
                                    val c = Client(sid, userId, outbox)
                                    client = c
                                    byUser.compute(userId) { _, set -> (set ?: ConcurrentHashMap.newKeySet()).apply { add(c) } }
                                    connectionCount.incrementAndGet()
                                    outbox.trySend("40" + buildJsonObject { put("sid", sid) })
                                    broadcastAll("presence:online", buildJsonObject { put("userId", userId) })
                                    c.offer(encodeEvent("presence:snapshot", buildJsonObject {
                                        put("onlineUserIds", JsonArray(onlineUserIds().map(::JsonPrimitive)))
                                    }))
                                }
                            }
                            '1' -> break
                            '2' -> client?.let { c ->
                                val name = eventName(payload.substring(1))
                                if (name == "presence:ping") {
                                    c.offer(encodeEvent("presence:pong", buildJsonObject { put("at", isoString(Instant.now())) }))
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: ClosedReceiveChannelException) {
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.debug("socket {} error: {}", sid, e.message)
        } finally {
            pinger.cancel()
            outbox.close()
            writer.cancel()
            client?.let { c ->
                connectionCount.decrementAndGet()
                val remaining = byUser.computeIfPresent(c.userId) { _, set -> set.remove(c); if (set.isEmpty()) null else set }
                if (remaining == null) broadcastAll("presence:offline", buildJsonObject { put("userId", c.userId) })
            }
        }
    }

    private fun parseToken(json: String): String? = runCatching {
        (AppJson.parseToJsonElement(json) as? JsonObject)?.str("token")
    }.getOrNull()

    private fun eventName(body: String): String? = runCatching {
        val rest = body.dropWhile { it.isDigit() }
        ((AppJson.parseToJsonElement(rest) as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.content
    }.getOrNull()

    fun shutdown() = scope.cancel()

    companion object {
        const val PING_INTERVAL_MS = 25_000L
        const val PING_TIMEOUT_MS = 20_000L
        const val MAX_PAYLOAD = 1_000_000
    }
}
