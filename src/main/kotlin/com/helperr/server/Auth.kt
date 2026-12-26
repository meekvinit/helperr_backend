package com.helperr.server

import com.auth0.jwk.JwkProvider
import com.auth0.jwk.JwkProviderBuilder
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.interfaces.DecodedJWT
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.mindrot.jbcrypt.BCrypt
import java.net.URI
import java.security.interfaces.RSAPublicKey
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.concurrent.TimeUnit

class AuthService(secret: String, private val googleClientIds: Set<String>) {
    private val algorithm = Algorithm.HMAC256(secret)
    private val verifier = JWT.require(algorithm).build()

    fun signToken(userId: String): String = JWT.create()
        .withSubject(userId)
        .withIssuedAt(Date())
        .withExpiresAt(Date.from(Instant.now().plus(Duration.ofDays(30))))
        .sign(algorithm)

    /** Returns the user id for a valid token, or null for a missing/invalid/expired one. */
    fun verifyToken(token: String?): String? {
        if (token.isNullOrBlank()) return null
        return try {
            verifier.verify(token).subject?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun hashPassword(password: String): String = withContext(Dispatchers.Default) {
        BCrypt.hashpw(password, BCrypt.gensalt(10))
    }

    suspend fun checkPassword(password: String, hash: String): Boolean = withContext(Dispatchers.Default) {
        try {
            BCrypt.checkpw(password, hash)
        } catch (_: Exception) {
            false
        }
    }

    val googleEnabled: Boolean get() = googleClientIds.isNotEmpty()

    private val googleJwks: JwkProvider by lazy {
        JwkProviderBuilder(URI("https://www.googleapis.com/oauth2/v3/certs").toURL())
            .cached(10, 24, TimeUnit.HOURS)
            .rateLimited(10, 1, TimeUnit.MINUTES)
            .build()
    }

    /** Verifies a Google ID token's signature, issuer, audience and expiry. */
    suspend fun verifyGoogleIdToken(idToken: String): DecodedJWT = withContext(Dispatchers.IO) {
        check(googleEnabled) { "Server is missing GOOGLE_CLIENT_IDS configuration." }
        val unverified = JWT.decode(idToken)
        val jwk = googleJwks.get(unverified.keyId)
        val alg = Algorithm.RSA256(jwk.publicKey as RSAPublicKey, null)
        JWT.require(alg)
            .withIssuer("accounts.google.com", "https://accounts.google.com")
            .withAnyOfAudience(*googleClientIds.toTypedArray())
            .acceptLeeway(30)
            .build()
            .verify(idToken)
    }
}

private val UserIdKey = AttributeKey<String>("helperr.userId")

lateinit var authService: AuthService

/** attachUser semantics: resolve the bearer token lazily; never blocks the request. */
val ApplicationCall.userId: String?
    get() {
        if (attributes.contains(UserIdKey)) return attributes[UserIdKey].takeIf { it.isNotEmpty() }
        val header = request.headers[HttpHeaders.Authorization] ?: ""
        val token = if (header.startsWith("Bearer ")) header.substring(7).trim() else null
        val id = authService.verifyToken(token)
        attributes.put(UserIdKey, id ?: "")
        return id
    }

class AuthRequired : RuntimeException("Authentication required")

/** requireAuth semantics: returns the user id or responds 401 via StatusPages. */
fun ApplicationCall.requireUserId(): String = userId ?: throw AuthRequired()

class ApiError(val status: HttpStatusCode, override val message: String) : RuntimeException(message)

fun fail(status: HttpStatusCode, message: String): Nothing = throw ApiError(status, message)
fun badRequest(message: String): Nothing = fail(HttpStatusCode.BadRequest, message)
fun forbidden(message: String): Nothing = fail(HttpStatusCode.Forbidden, message)
fun notFound(message: String): Nothing = fail(HttpStatusCode.NotFound, message)

suspend fun ApplicationCall.respondError(status: HttpStatusCode, message: String) = respond(status, errorJson(message))
