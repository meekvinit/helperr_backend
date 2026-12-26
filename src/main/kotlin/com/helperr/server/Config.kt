package com.helperr.server

import java.io.File
import java.time.ZoneId

data class Config(
    val port: Int,
    val mongoUri: String,
    val mongoDb: String,
    val jwtSecret: String,
    val googleClientIds: Set<String>,
    val uploadsDir: File,
    val zone: ZoneId,
) {
    companion object {
        fun load(envFile: File = File(".env")): Config {
            val fileVars = if (envFile.isFile) parseDotEnv(envFile.readText()) else emptyMap()
            fun get(key: String): String? = System.getenv(key)?.takeIf { it.isNotBlank() } ?: fileVars[key]?.takeIf { it.isNotBlank() }

            val mongoUri = get("MONGODB_URI") ?: error("MONGODB_URI is required (set it in backend/.env or the environment)")
            val jwtSecret = get("JWT_SECRET") ?: error("JWT_SECRET is required (at least 32 characters)")
            require(jwtSecret.toByteArray().size >= 32) { "JWT_SECRET must be at least 32 bytes" }
            return Config(
                port = get("PORT")?.toIntOrNull() ?: 3001,
                mongoUri = mongoUri,
                mongoDb = get("MONGODB_DB") ?: "helperr",
                jwtSecret = jwtSecret,
                googleClientIds = get("GOOGLE_CLIENT_IDS")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet(),
                uploadsDir = File(get("UPLOADS_DIR") ?: "uploads").absoluteFile,
                zone = ZoneId.of(get("TZ") ?: "Asia/Kolkata"),
            )
        }

        fun parseDotEnv(text: String): Map<String, String> = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains('=') }
            .associate { line ->
                val idx = line.indexOf('=')
                val key = line.substring(0, idx).trim().removePrefix("export ").trim()
                var value = line.substring(idx + 1).trim()
                if (value.length >= 2 && ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith('\'') && value.endsWith('\'')))) {
                    value = value.substring(1, value.length - 1)
                }
                key to value
            }
    }
}
