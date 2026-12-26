package com.helperr.server.routes

import com.helperr.server.*
import com.helperr.server.db.isDuplicateKey
import com.helperr.server.domain.TaskDerivations
import io.ktor.server.plugins.ratelimit.*
import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.*
import org.bson.Document
import org.slf4j.LoggerFactory
import java.net.URLEncoder
import java.time.LocalDate
import java.util.Date

private val log = LoggerFactory.getLogger("com.helperr.server.routes.Auth")

private fun dicebear(name: String) =
    "https://api.dicebear.com/9.x/initials/svg?seed=" + URLEncoder.encode(name, Charsets.UTF_8).replace("+", "%20")

private fun AppContext.newUserDoc(name: String, email: String, avatar: String, authProvider: String, isVerified: Boolean): Document {
    val location = Document("neighborhood", "").append("city", "").append("state", "").append("zip", "")
        .append("lat", null).append("lng", null)
    return Document("_id", newId())
        .append("name", name)
        .append("shortName", TaskDerivations.shortName(name))
        .append("email", email)
        .append("avatar", avatar)
        .append("authProvider", authProvider)
        .append("location", location)
        .append("isVerified", isVerified)
        .append("memberSince", LocalDate.now(config.zone).toString())
        .append("rating", 5.0)
        .append("reviewCount", 0)
        .append("completedJobs", 0)
        .append("onTimePayRate", 100)
        .append("escrowBalance", 0)
        .append("savedHelperIds", emptyList<String>())
        .append("subscriptionActive", false)
        .append("skills", emptyList<String>())
        .append("hourlyRate", null)
        .append("bio", "")
        .append("createdAt", Date())
}

val AUTH_RATE_LIMIT = RateLimitName("auth")

fun Route.authRoutes(ctx: AppContext) = with(ctx) {
  rateLimit(AUTH_RATE_LIMIT) {
    post("/api/auth/google") {
        val body = call.jsonBody()
        val idToken = body.str("idToken")
        if (idToken.isNullOrEmpty()) badRequest("idToken is required")

        val payload = try {
            auth.verifyGoogleIdToken(idToken)
        } catch (e: Exception) {
            log.warn("Google token verification failed: {}", e.message)
            fail(HttpStatusCode.Unauthorized, "Google sign-in failed. Please try again.")
        }
        val email = payload.getClaim("email").asString()?.trim()?.lowercase()
        if (email.isNullOrEmpty()) badRequest("Google account has no email")
        val googleId = payload.subject

        var user = store.getUserByGoogleIdOrEmail(googleId, email)
        if (user == null) {
            val name = payload.getClaim("name").asString()?.takeIf { it.isNotBlank() } ?: email.substringBefore('@')
            val doc = newUserDoc(
                name, email, payload.getClaim("picture").asString()?.takeIf { it.isNotBlank() } ?: dicebear(name),
                "google", payload.getClaim("email_verified").asBoolean() == true,
            ).append("googleId", googleId)
            user = try {
                store.insertUser(doc); doc
            } catch (e: Exception) {
                if (e.isDuplicateKey()) store.getUserByGoogleIdOrEmail(googleId, email) ?: throw e else throw e
            }
        }
        call.respond(buildJsonObject {
            put("token", auth.signToken(user.id()))
            put("user", userJson(user)!!)
        })
    }

    post("/api/auth/email") {
        val body = call.jsonBody()
        val email = (body.str("email") ?: "").trim().lowercase()
        val password = body.str("password")
        if (email.isEmpty() || !email.contains('@') || email.length > 254) badRequest("A valid email is required")
        if (password.isNullOrEmpty() || password.length < 6) badRequest("Password must be at least 6 characters")
        if (password.length > 72) badRequest("Password must be at most 72 characters")

        val existing = store.getUserByEmail(email)
        if (existing == null) {
            val name = body.str("name")?.trim()?.takeIf { it.isNotEmpty() }?.take(80) ?: email.substringBefore('@')
            val doc = newUserDoc(name, email, dicebear(name), "password", false)
                .append("passwordHash", auth.hashPassword(password))
            try {
                store.insertUser(doc)
            } catch (e: Exception) {
                if (e.isDuplicateKey()) fail(HttpStatusCode.Conflict, "An account with this email was just created. Please sign in.")
                throw e
            }
            call.respond(HttpStatusCode.Created, buildJsonObject {
                put("token", auth.signToken(doc.id()))
                put("user", userJson(doc)!!)
                put("isNewAccount", true)
            })
            return@post
        }

        val hash = existing.str("passwordHash")
        if (hash.isNullOrEmpty()) badRequest("This email is linked to a Google account. Please sign in with Google.")
        if (!auth.checkPassword(password, hash)) fail(HttpStatusCode.Unauthorized, "Invalid password")

        call.respond(buildJsonObject {
            put("token", auth.signToken(existing.id()))
            put("user", userJson(existing)!!)
        })
    }
  }

    get("/api/auth/me") {
        val uid = call.requireUserId()
        val user = store.getUser(uid) ?: notFound("User not found")
        call.respond(userJson(user)!!)
    }
}
