package com.helperr.server.routes

import com.helperr.server.*
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.jvm.javaio.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.security.SecureRandom

const val MAX_UPLOAD_BYTES = 50L * 1024 * 1024

/** MIME type → stored extension. Only media types the apps send are accepted. */
private val ALLOWED_MEDIA = mapOf(
    "image/jpeg" to ".jpg", "image/jpg" to ".jpg", "image/png" to ".png", "image/webp" to ".webp",
    "image/gif" to ".gif", "image/heic" to ".heic", "image/heif" to ".heif",
    "video/mp4" to ".mp4", "video/quicktime" to ".mp4", "video/3gpp" to ".mp4", "video/webm" to ".mp4",
    "video/x-m4v" to ".mp4",
)
private val ALLOWED_EXT = setOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".heic", ".heif")
private val rng = SecureRandom()

private fun randomHex(bytes: Int): String = ByteArray(bytes).also(rng::nextBytes).joinToString("") { "%02x".format(it) }

fun Route.uploadRoutes(ctx: AppContext) = with(ctx) {
    post("/api/upload") {
        call.requireUserId()
        val declared = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (declared != null && declared > MAX_UPLOAD_BYTES + 64 * 1024) fail(HttpStatusCode.PayloadTooLarge, "File too large (max 50 MB)")

        val dir = config.uploadsDir.apply { mkdirs() }
        var savedName: String? = null
        var tooLarge = false
        var badType = false

        val multipart = call.receiveMultipart(formFieldLimit = MAX_UPLOAD_BYTES + 1)
        multipart.forEachPart { part ->
            try {
                if (part is PartData.FileItem && part.name == "file" && savedName == null && !tooLarge && !badType) {
                    val mime = part.contentType?.withoutParameters()?.toString()?.lowercase()
                    val mapped = mime?.let { ALLOWED_MEDIA[it] }
                    if (mapped == null) { badType = true; return@forEachPart }
                    val isVideo = mime.startsWith("video/")
                    val origExt = part.originalFileName?.substringAfterLast('.', "")?.lowercase()?.let { if (it.isEmpty()) "" else ".$it" } ?: ""
                    val ext = if (isVideo) ".mp4" else origExt.takeIf { it in ALLOWED_EXT } ?: mapped
                    val name = randomHex(16) + ext
                    val tmp = File(dir, "$name.part")
                    val ok = withContext(Dispatchers.IO) {
                        part.provider().toInputStream().use { input ->
                            tmp.outputStream().buffered().use { out ->
                                val buf = ByteArray(64 * 1024)
                                var total = 0L
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    total += n
                                    if (total > MAX_UPLOAD_BYTES) return@use false
                                    out.write(buf, 0, n)
                                }
                                true
                            }
                        }
                    }
                    if (!ok) { tmp.delete(); tooLarge = true; return@forEachPart }
                    // Video is stored as-is: no transcoder is bundled (the JS version used ffmpeg).
                    if (!tmp.renameTo(File(dir, name))) { tmp.delete(); error("Could not store upload") }
                    savedName = name
                }
            } finally {
                part.dispose()
            }
        }
        if (tooLarge) fail(HttpStatusCode.PayloadTooLarge, "File too large (max 50 MB)")
        if (badType) badRequest("Unsupported file type")
        val name = savedName ?: badRequest("file is required")
        call.respond(HttpStatusCode.Created, buildJsonObject { put("url", "/uploads/$name") })
    }
}
