package com.helperr.server.db

import com.mongodb.ConnectionString
import com.mongodb.MongoClientSettings
import com.mongodb.MongoWriteException
import com.mongodb.ErrorCategory
import com.mongodb.client.model.IndexOptions
import com.mongodb.client.model.Indexes
import com.mongodb.kotlin.client.coroutine.MongoClient
import com.mongodb.kotlin.client.coroutine.MongoCollection
import com.mongodb.kotlin.client.coroutine.MongoDatabase
import de.bwaldvogel.mongo.MongoServer
import de.bwaldvogel.mongo.backend.memory.MemoryBackend
import org.bson.Document
import java.util.concurrent.TimeUnit

class Mongo(uri: String, dbName: String) : AutoCloseable {
    /** True when running against the embedded in-memory server (`MONGODB_URI=memory`); data is lost on restart. */
    val inMemory: Boolean = uri.trim().equals(MEMORY_URI, ignoreCase = true)

    private val memoryServer: MongoServer? = if (inMemory) MongoServer(MemoryBackend()) else null
    private val connectionUri: String =
        memoryServer?.let { it.bind("127.0.0.1", 0); "mongodb://127.0.0.1:${it.localAddress.port}" } ?: uri

    private val client: MongoClient = MongoClient.create(
        MongoClientSettings.builder()
            .applyConnectionString(ConnectionString(connectionUri))
            .applicationName("helperr-backend")
            .applyToConnectionPoolSettings { it.maxSize(200).minSize(4).maxConnectionIdleTime(60, TimeUnit.SECONDS) }
            .applyToSocketSettings { it.connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS) }
            .applyToClusterSettings { it.serverSelectionTimeout(15, TimeUnit.SECONDS) }
            .retryWrites(true)
            .retryReads(true)
            .build()
    )
    val db: MongoDatabase = client.getDatabase(dbName)

    val users: MongoCollection<Document> = db.getCollection("users")
    val tasks: MongoCollection<Document> = db.getCollection("tasks")
    val bids: MongoCollection<Document> = db.getCollection("bids")
    val conversations: MongoCollection<Document> = db.getCollection("conversations")
    val messages: MongoCollection<Document> = db.getCollection("messages")
    val reviews: MongoCollection<Document> = db.getCollection("reviews")
    val categories: MongoCollection<Document> = db.getCollection("categories")
    val stats: MongoCollection<Document> = db.getCollection("stats")

    suspend fun ping() {
        db.runCommand(Document("ping", 1))
    }

    suspend fun ensureIndexes() {
        users.createIndex(Indexes.ascending("email"), IndexOptions().unique(true).sparse(true).name("email_unique"))
        users.createIndex(Indexes.ascending("googleId"), IndexOptions().unique(true).sparse(true).name("googleId_unique"))
        if (!inMemory) users.createIndex(Indexes.geo2dsphere("geo"), IndexOptions().name("geo_2dsphere"))
        users.createIndex(Indexes.ascending("category"), IndexOptions().name("category"))

        tasks.createIndex(Indexes.descending("createdAt"), IndexOptions().name("createdAt_desc"))
        tasks.createIndex(Indexes.compoundIndex(Indexes.ascending("posterId"), Indexes.descending("createdAt")), IndexOptions().name("poster_createdAt"))
        tasks.createIndex(Indexes.compoundIndex(Indexes.ascending("assignedHelperId"), Indexes.descending("createdAt")), IndexOptions().name("helper_createdAt"))
        tasks.createIndex(Indexes.compoundIndex(Indexes.ascending("category"), Indexes.descending("createdAt")), IndexOptions().name("category_createdAt"))

        bids.createIndex(Indexes.compoundIndex(Indexes.ascending("taskId"), Indexes.ascending("helperId")), IndexOptions().unique(true).name("task_helper_unique"))
        bids.createIndex(Indexes.compoundIndex(Indexes.ascending("helperId"), Indexes.ascending("taskId")), IndexOptions().name("helper_task"))
        bids.createIndex(Indexes.compoundIndex(Indexes.ascending("taskId"), Indexes.ascending("status")), IndexOptions().name("task_status"))

        conversations.createIndex(Indexes.ascending("pairKey"), IndexOptions().unique(true).name("pairKey_unique"))
        conversations.createIndex(Indexes.compoundIndex(Indexes.ascending("participants"), Indexes.descending("lastMessageAt")), IndexOptions().name("participants_lastMessageAt"))

        messages.createIndex(Indexes.compoundIndex(Indexes.ascending("conversationId"), Indexes.ascending("timestamp")), IndexOptions().name("conversation_timestamp"))
        messages.createIndex(Indexes.ascending("bidId"), IndexOptions().sparse(true).name("bidId"))

        reviews.createIndex(Indexes.ascending("revieweeId"), IndexOptions().name("revieweeId"))
    }

    override fun close() {
        client.close()
        memoryServer?.shutdownNow()
    }

    companion object {
        const val MEMORY_URI = "memory"
    }
}

fun Throwable.isDuplicateKey(): Boolean =
    this is MongoWriteException && ErrorCategory.fromErrorCode(error.code) == ErrorCategory.DUPLICATE_KEY
