package com.helperr.server

import com.helperr.server.db.Mappers
import com.helperr.server.db.Mongo
import com.helperr.server.db.Store
import com.helperr.server.realtime.SocketIoHub
import com.helperr.server.routes.AppContext
import io.ktor.client.plugins.websocket.*
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import io.ktor.websocket.*
import java.io.File
import java.time.ZoneId
import kotlin.test.*

/** HTTP/WebSocket behaviour that is decided before any database access (no MongoDB needed). */
class ApiNoDbTest {
    private val auth = AuthService("t".repeat(48), emptySet()).also { authService = it }
    private val mongo = Mongo("mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=300", "test")
    private val config = Config(0, "", "test", "t".repeat(48), emptySet(), File("target/test-uploads"), ZoneId.of("Asia/Kolkata"))
    private val store = Store(mongo)
    private val ctx = AppContext(config, store, Mappers(config.zone), SocketIoHub(auth, store), auth)
    private val bearer = "Bearer " + auth.signToken("u-test")

    private fun test(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { module(ctx) }
        block()
    }

    @Test fun unknownApiRouteIs404Json() = test {
        val r = client.get("/api/does-not-exist")
        assertEquals(HttpStatusCode.NotFound, r.status)
        assertEquals("""{"error":"Not found"}""", r.bodyAsText())
    }

    @Test fun authRequired() = test {
        for (path in listOf("/api/auth/me", "/api/conversations")) {
            assertEquals(HttpStatusCode.Unauthorized, client.get(path).status)
            assertEquals(HttpStatusCode.Unauthorized, client.get(path) { header(HttpHeaders.Authorization, "Bearer junk") }.status)
        }
        val r = client.post("/api/upload")
        assertEquals(HttpStatusCode.Unauthorized, r.status)
        assertEquals("""{"error":"Authentication required"}""", r.bodyAsText())
    }

    @Test fun emailValidation() = test {
        val r = client.post("/api/auth/email") { contentType(ContentType.Application.Json); setBody("""{"email":"nope","password":"secret1"}""") }
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertEquals("""{"error":"A valid email is required"}""", r.bodyAsText())
        val r2 = client.post("/api/auth/email") { contentType(ContentType.Application.Json); setBody("""{"email":"a@b.co","password":"123"}""") }
        assertEquals("""{"error":"Password must be at least 6 characters"}""", r2.bodyAsText())
    }

    @Test fun malformedJsonIs400() = test {
        val r = client.post("/api/conversations") {
            header(HttpHeaders.Authorization, bearer); contentType(ContentType.Application.Json); setBody("{oops")
        }
        assertEquals(HttpStatusCode.BadRequest, r.status)
        val r2 = client.post("/api/conversations") {
            header(HttpHeaders.Authorization, bearer); contentType(ContentType.Application.Json); setBody("{}")
        }
        assertEquals("""{"error":"participantId is required"}""", r2.bodyAsText())
    }

    @Test fun uploadRejectsDisallowedType() = test {
        val r = client.submitFormWithBinaryData("/api/upload", formData {
            append("file", "<script>".toByteArray(), Headers.build {
                append(HttpHeaders.ContentType, "text/html"); append(HttpHeaders.ContentDisposition, "filename=\"x.html\"")
            })
        }) { header(HttpHeaders.Authorization, bearer) }
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertEquals("""{"error":"Unsupported file type"}""", r.bodyAsText())
    }

    @Test fun uploadStoresImage() = test {
        val r = client.submitFormWithBinaryData("/api/upload", formData {
            append("file", byteArrayOf(1, 2, 3), Headers.build {
                append(HttpHeaders.ContentType, "image/png"); append(HttpHeaders.ContentDisposition, "filename=\"a.png\"")
            })
        }) { header(HttpHeaders.Authorization, bearer) }
        assertEquals(HttpStatusCode.Created, r.status)
        val url = Regex("\"url\":\"(/uploads/[0-9a-f]{32}\\.png)\"").find(r.bodyAsText())?.groupValues?.get(1)
        assertNotNull(url)
        val get = client.get(url)
        assertEquals(HttpStatusCode.OK, get.status)
        assertContentEquals(byteArrayOf(1, 2, 3), get.readRawBytes())
        assertEquals("nosniff", get.headers["X-Content-Type-Options"])
    }

    @Test fun socketIoHandshakeAndBadAuth() = test {
        val ws = createClient { install(WebSockets) }
        ws.webSocket("/socket.io/?EIO=4&transport=websocket") {
            val open = (incoming.receive() as Frame.Text).readText()
            assertTrue(open.startsWith("0{") && open.contains("\"sid\""), open)
            send(Frame.Text("""40{"token":"bad"}"""))
            val reply = (incoming.receive() as Frame.Text).readText()
            assertTrue(reply.startsWith("44"), reply)
        }
    }
}
