package com.helperr.server

import com.helperr.server.db.Mappers
import com.helperr.server.db.Mongo
import com.helperr.server.db.Seed
import com.helperr.server.db.Store
import com.helperr.server.realtime.SocketIoHub
import com.helperr.server.routes.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.http.content.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.*
import io.ktor.server.plugins.autohead.*
import io.ktor.server.plugins.calllogging.*
import io.ktor.server.plugins.compression.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.defaultheaders.*
import io.ktor.server.plugins.partialcontent.*
import io.ktor.server.plugins.ratelimit.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import org.slf4j.event.Level
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val appLog = LoggerFactory.getLogger("com.helperr.server")

fun main() {
    val config = Config.load()
    val mongo = Mongo(config.mongoUri, config.mongoDb)
    try {
        runBlocking {
            mongo.ping()
            mongo.ensureIndexes()
            Seed.run(mongo)
        }
    } catch (e: Exception) {
        appLog.error("Cannot connect to MongoDB ({}). Check MONGODB_URI, Atlas Network Access, and that port 27017 is reachable.", e.javaClass.simpleName)
        mongo.close()
        kotlin.system.exitProcess(1)
    }
    if (mongo.inMemory) appLog.warn("Using IN-MEMORY database (MONGODB_URI=memory): all data is lost when the server stops.")
    else appLog.info("Connected to MongoDB database '{}'", config.mongoDb)

    authService = AuthService(config.jwtSecret, config.googleClientIds)
    val store = Store(mongo)
    val hub = SocketIoHub(authService, store)
    val ctx = AppContext(config, store, Mappers(config.zone), hub, authService)

    val server = embeddedServer(Netty, port = config.port, host = "0.0.0.0") { module(ctx) }
    Runtime.getRuntime().addShutdownHook(Thread {
        appLog.info("Shutting down…")
        hub.shutdown()
        server.stop(1_000, 5_000)
        mongo.close()
    })
    appLog.info("Helperr API listening on http://0.0.0.0:{}", config.port)
    server.start(wait = true)
}

fun Application.module(ctx: AppContext) {
    install(DefaultHeaders) {
        header("X-Content-Type-Options", "nosniff")
        header("X-Frame-Options", "DENY")
        header("Referrer-Policy", "no-referrer")
    }
    install(CallLogging) {
        level = Level.INFO
        filter { it.request.path().startsWith("/api") }
        format { call -> "${call.request.httpMethod.value} ${call.request.path()} -> ${call.response.status()?.value}" }
    }
    install(ContentNegotiation) { json(AppJson) }
    install(Compression) {
        gzip { priority = 1.0; minimumSize(1024) }
        deflate { priority = 0.9; minimumSize(1024) }
    }
    install(PartialContent)
    install(AutoHeadResponse)
    install(RateLimit) {
        // Slows credential stuffing / brute force on login without affecting normal use.
        register(AUTH_RATE_LIMIT) {
            rateLimiter(limit = 20, refillPeriod = 1.minutes)
            requestKey { it.request.origin.remoteAddress }
        }
    }
    install(WebSockets) {
        pingPeriod = null // Engine.IO does its own ping/pong
        timeout = 60.seconds
        maxFrameSize = SocketIoHub.MAX_PAYLOAD.toLong()
        masking = false
    }
    install(StatusPages) {
        exception<ApiError> { call, e -> call.respondError(e.status, e.message) }
        exception<AuthRequired> { call, _ -> call.respondError(HttpStatusCode.Unauthorized, "Authentication required") }
        exception<BadRequestException> { call, _ -> call.respondError(HttpStatusCode.BadRequest, "Invalid request") }
        exception<Throwable> { call, e ->
            appLog.error("Unhandled error on {} {}", call.request.httpMethod.value, call.request.path(), e)
            call.respondError(HttpStatusCode.InternalServerError, "Internal server error")
        }
        status(HttpStatusCode.TooManyRequests) { call, _ ->
            call.respondError(HttpStatusCode.TooManyRequests, "Too many requests, please try again later")
        }
    }

    routing {
        webSocket("/socket.io/") { ctx.hub.handle(this) }

        staticFiles("/uploads", ctx.config.uploadsDir.apply { mkdirs() }) {
            enableAutoHeadResponse()
            cacheControl { listOf(CacheControl.MaxAge(maxAgeSeconds = 7 * 24 * 3600)) }
        }

        authRoutes(ctx)
        userRoutes(ctx)
        taskRoutes(ctx)
        bidRoutes(ctx)
        conversationRoutes(ctx)
        uploadRoutes(ctx)
        miscRoutes(ctx)

        route("/api/{...}") {
            handle { call.respondError(HttpStatusCode.NotFound, "Not found") }
        }
    }
}
