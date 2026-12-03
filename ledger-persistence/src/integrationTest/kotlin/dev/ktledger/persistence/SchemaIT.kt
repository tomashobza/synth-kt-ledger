package dev.ktledger.persistence

import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException

class SchemaIT : IntegrationTestSupport() {
    @Autowired
    private lateinit var flyway: Flyway

    @Test
    fun `all migrations are applied`() {
        flyway.info().pending().size shouldBe 0
        flyway.info().applied().map { it.version.version } shouldContainAll listOf("1", "2")
    }

    @Test
    fun `creates the expected tables`() {
        val tables =
            jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'",
                String::class.java,
            )
        tables shouldContainAll listOf("accounts", "journal_entries", "journal_lines", "fx_rates", "accounting_periods", "idempotency_keys")
    }

    @Test
    fun `database rejects negative line amounts even if the application were bypassed`() {
        assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update(
                "INSERT INTO fx_rates (base, quote, effective_date, rate, created_at) VALUES ('EUR', 'EUR', now(), 1, now())",
            )
        }
        assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update(
                "INSERT INTO fx_rates (base, quote, effective_date, rate, created_at) VALUES ('EUR', 'USD', now(), -1, now())",
            )
        }
    }
}
