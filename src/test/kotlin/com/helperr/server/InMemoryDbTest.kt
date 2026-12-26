package com.helperr.server

import com.helperr.server.db.Mappers
import com.helperr.server.db.Mongo
import com.helperr.server.db.Seed
import com.helperr.server.db.Store
import com.helperr.server.realtime.SocketIoHub
import com.helperr.server.routes.AppContext
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import java.io.File
import java.time.ZoneId
import kotlin.test.*

/** End-to-end API flow against the embedded in-memory database (MONGODB_URI=memory). */
class InMemoryDbTest {
    private val auth = AuthService("m".repeat(48), emptySet()).also { authService = it }
    private val mongo = Mongo(Mongo.MEMORY_URI, "test").also { runBlocking { it.ping(); it.ensureIndexes(); Seed.run(it) } }
    private val config = Config(0, Mongo.MEMORY_URI, "test", "m".repeat(48), emptySet(), File("target/test-uploads"), ZoneId.of("Asia/Kolkata"))
    private val store = Store(mongo)
    private val ctx = AppContext(config, store, Mappers(config.zone), SocketIoHub(auth, store), auth)

    @AfterTest fun close() = mongo.close()

    private suspend fun ApplicationTestBuilder.call(method: HttpMethod, path: String, body: String? = null, token: String? = null): Pair<HttpStatusCode, JsonElement> {
        val r = client.request(path) {
            this.method = method
            token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
            body?.let { contentType(ContentType.Application.Json); setBody(it) }
        }
        return r.status to Json.parseToJsonElement(r.bodyAsText())
    }

    private val JsonElement.o get() = jsonObject
    private fun JsonElement.s(k: String) = jsonObject[k]!!.jsonPrimitive.content

    @Test fun fullTaskLifecycle() = testApplication {
        application { module(ctx) }
        assertEquals(8, call(HttpMethod.Get, "/api/categories").second.jsonArray.size)

        val (s1, poster) = call(HttpMethod.Post, "/api/auth/email", """{"email":"p@t.co","password":"secret1","name":"Poster One"}""")
        assertEquals(HttpStatusCode.Created, s1)
        val helper = call(HttpMethod.Post, "/api/auth/email", """{"email":"h@t.co","password":"secret1","name":"Helper Two"}""").second
        val pt = poster.s("token"); val ht = helper.s("token"); val hid = helper.o["user"]!!.s("id")
        assertEquals(HttpStatusCode.Unauthorized, call(HttpMethod.Post, "/api/auth/email", """{"email":"p@t.co","password":"wrong12"}""").first)

        val task = call(HttpMethod.Post, "/api/tasks", """{"title":"Fix tap","category":"plumbing","rateType":"hourly","hourlyRate":400,"estimatedHours":2,"location":{"neighborhood":"Koramangala"}}""", pt).second
        val tid = task.s("id")
        assertEquals("open", task.s("status"))
        val list = call(HttpMethod.Get, "/api/tasks?category=plumbing").second.jsonArray
        assertTrue(list.any { it.s("id") == tid } && list.all { it.s("category") == "plumbing" })

        val bid = call(HttpMethod.Post, "/api/tasks/$tid/bids", """{"proposedRate":350,"message":"hi"}""", ht).second
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, "/api/tasks/$tid/bids", """{"proposedRate":350}""", ht).first)
        assertEquals("accepted", call(HttpMethod.Patch, "/api/bids/${bid.s("id")}", """{"status":"accepted"}""", pt).second.s("status"))

        val conv = call(HttpMethod.Post, "/api/conversations", """{"participantId":"$hid","taskId":"$tid"}""", pt).second
        call(HttpMethod.Post, "/api/conversations/${conv.s("id")}/messages", """{"content":"Hello"}""", pt)
        val msgs = call(HttpMethod.Get, "/api/conversations/${conv.s("id")}/messages", token = ht).second.jsonArray
        assertTrue(msgs.any { it.s("content") == "Hello" })

        assertEquals(HttpStatusCode.OK, call(HttpMethod.Post, "/api/tasks/$tid/complete", """{"rating":5}""", pt).first)
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, "/api/tasks/$tid/complete", """{"rating":5}""", pt).first)
        val h = call(HttpMethod.Get, "/api/users/$hid", token = pt).second
        assertEquals("1", h.s("completedJobs")); assertEquals("1", h.s("reviewCount"))
    }

    @Test fun radarCandidatesFilterByDistanceInMemory() = runBlocking {
        mongo.users.insertMany(listOf(
            org.bson.Document("_id", "near").append("geo", Store.geoPoint(12.97, 77.59)),
            org.bson.Document("_id", "far").append("geo", Store.geoPoint(28.61, 77.20)),
        ))
        assertEquals(listOf("near"), store.radarCandidates(listOf("near", "far"), null, 12.95, 77.60).map { it.getString("_id") })
    }
}
