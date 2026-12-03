package dev.ktledger.persistence.repository

import dev.ktledger.domain.EntryId
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant

data class IdempotencyRecord(
    val key: String,
    val requestHash: String,
    val entryId: EntryId,
)

@Repository
class IdempotencyRepository(
    private val jdbc: JdbcClient,
) {
    /**
     * Serialises requests that share [key] until the surrounding transaction ends. A transaction-scoped
     * advisory lock avoids a unique-violation race between "check" and "insert".
     */
    fun lock(key: String) {
        jdbc
            .sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
            .param("key", key)
            .query { _, _ -> Unit }
            .single()
    }

    fun find(key: String): IdempotencyRecord? =
        jdbc
            .sql("SELECT * FROM idempotency_keys WHERE idempotency_key = :key")
            .param("key", key)
            .query {
                rs,
                _,
                ->
                IdempotencyRecord(rs.getString("idempotency_key"), rs.getString("request_hash"), EntryId(rs.uuid("entry_id")))
            }.optional()
            .orElse(null)

    fun insert(
        record: IdempotencyRecord,
        at: Instant,
    ) {
        jdbc
            .sql("INSERT INTO idempotency_keys (idempotency_key, request_hash, entry_id, created_at) VALUES (:key, :hash, :entryId, :at)")
            .param("key", record.key)
            .param("hash", record.requestHash)
            .param("entryId", record.entryId.value)
            .param("at", at.toDb())
            .update()
    }
}
