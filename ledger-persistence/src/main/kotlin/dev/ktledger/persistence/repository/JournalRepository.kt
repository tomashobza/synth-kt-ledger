package dev.ktledger.persistence.repository

import dev.ktledger.domain.AccountId
import dev.ktledger.domain.EntryAlreadyReversedException
import dev.ktledger.domain.EntryId
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.balance.LineTotals
import dev.ktledger.domain.journal.JournalEntry
import dev.ktledger.domain.journal.JournalLine
import dev.ktledger.domain.money.Money
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.ResultSet
import java.time.LocalDate
import java.time.YearMonth
import java.util.Currency
import java.util.UUID

data class EntryQuery(
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val accountId: AccountId? = null,
    val limit: Int = 50,
    val offset: Long = 0,
)

data class EntryPage(
    val entries: List<JournalEntry>,
    val total: Long,
)

/** Debit/credit sums for one account and side, before currencies are attached. */
private data class SideSum(
    val accountId: AccountId,
    val side: Side,
    val currency: Currency,
    val amount: BigDecimal,
    val functionalAmount: BigDecimal,
)

@Repository
class JournalRepository(
    private val jdbc: JdbcClient,
    private val jdbcTemplate: JdbcTemplate,
) {
    fun insert(entry: JournalEntry) {
        try {
            jdbc
                .sql(
                    """
                    INSERT INTO journal_entries (id, entry_date, description, reference, functional_currency, reversal_of, posted_at)
                    VALUES (:id, :entryDate, :description, :reference, :currency, :reversalOf, :postedAt)
                    """.trimIndent(),
                ).param("id", entry.id.value)
                .param("entryDate", entry.entryDate)
                .param("description", entry.description)
                .param("reference", entry.reference)
                .param("currency", entry.functionalCurrency.currencyCode)
                .param("reversalOf", entry.reversalOf?.value)
                .param("postedAt", entry.postedAt.toDb())
                .update()
        } catch (e: DuplicateKeyException) {
            val original = entry.reversalOf ?: throw e
            throw EntryAlreadyReversedException(original.toString(), e)
        }
        jdbcTemplate.batchUpdate(
            """
            INSERT INTO journal_lines (entry_id, line_no, account_id, side, amount, currency, functional_amount, fx_rate, memo)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            entry.lines.mapIndexed { index, line ->
                arrayOf<Any?>(
                    entry.id.value,
                    index + 1,
                    line.accountId.value,
                    line.side.name,
                    line.amount.amount,
                    line.amount.currency.currencyCode,
                    line.functionalAmount.amount,
                    line.fxRate,
                    line.memo,
                )
            },
        )
    }

    fun findById(id: EntryId): JournalEntry? = load(listOf(id.value)).firstOrNull()

    fun findReversalOf(id: EntryId): JournalEntry? =
        jdbc
            .sql("SELECT id FROM journal_entries WHERE reversal_of = :id")
            .param("id", id.value)
            .query(UUID::class.java)
            .optional()
            .map { load(listOf(it)).single() }
            .orElse(null)

    fun find(query: EntryQuery): EntryPage {
        val where =
            """
            WHERE (CAST(:from AS DATE) IS NULL OR e.entry_date >= :from)
              AND (CAST(:to AS DATE) IS NULL OR e.entry_date <= :to)
              AND (CAST(:accountId AS UUID) IS NULL OR EXISTS (
                    SELECT 1 FROM journal_lines l WHERE l.entry_id = e.id AND l.account_id = :accountId))
            """.trimIndent()

        fun JdbcClient.StatementSpec.bind() =
            param("from", query.from).param("to", query.to).param("accountId", query.accountId?.value)

        val total =
            jdbc
                .sql("SELECT count(*) FROM journal_entries e $where")
                .bind()
                .query(Long::class.java)
                .single()
        val ids =
            jdbc
                .sql("SELECT e.id FROM journal_entries e $where ORDER BY e.entry_date, e.entry_no LIMIT :limit OFFSET :offset")
                .bind()
                .param("limit", query.limit)
                .param("offset", query.offset)
                .query(UUID::class.java)
                .list()
        return EntryPage(load(ids), total)
    }

    /**
     * Debit and credit totals per account for entries dated in `[from, to]`; a null bound is open.
     * Accounts without lines in the range are absent from the result.
     */
    fun totalsByAccount(
        functionalCurrency: Currency,
        to: LocalDate,
        from: LocalDate? = null,
        accountIds: Collection<AccountId>? = null,
    ): Map<AccountId, LineTotals> {
        if (accountIds != null && accountIds.isEmpty()) return emptyMap()
        val sums =
            jdbc
                .sql(
                    """
                    SELECT l.account_id, l.side, l.currency, sum(l.amount) AS amount, sum(l.functional_amount) AS functional_amount
                    FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id
                    WHERE e.entry_date <= :to
                      AND (CAST(:from AS DATE) IS NULL OR e.entry_date >= :from)
                      ${if (accountIds != null) "AND l.account_id IN (:ids)" else ""}
                    GROUP BY l.account_id, l.side, l.currency
                    """.trimIndent(),
                ).param("to", to)
                .param("from", from)
                .apply { if (accountIds != null) param("ids", accountIds.map { it.value }) }
                .query { rs, _ ->
                    SideSum(
                        AccountId(rs.uuid("account_id")),
                        Side.valueOf(rs.getString("side")),
                        Currency.getInstance(rs.getString("currency")),
                        rs.getBigDecimal("amount"),
                        rs.getBigDecimal("functional_amount"),
                    )
                }.list()
        return sums.groupBy { it.accountId }.mapValues { (_, parts) ->
            parts.fold(LineTotals.zero(parts.first().currency, functionalCurrency)) { acc, part ->
                val native = Money.of(part.amount, part.currency)
                val functional = Money.of(part.functionalAmount, functionalCurrency)
                val zeroNative = Money.zero(part.currency)
                val zeroFunctional = Money.zero(functionalCurrency)
                acc +
                    if (part.side == Side.DEBIT) {
                        LineTotals(native, zeroNative, functional, zeroFunctional)
                    } else {
                        LineTotals(zeroNative, native, zeroFunctional, functional)
                    }
            }
        }
    }

    fun firstEntryMonth(): YearMonth? =
        jdbc
            .sql("SELECT min(entry_date) FROM journal_entries")
            .query { rs, _ -> rs.getObject(1, LocalDate::class.java) }
            .optional()
            .map(YearMonth::from)
            .orElse(null)

    private fun load(ids: List<UUID>): List<JournalEntry> {
        if (ids.isEmpty()) return emptyList()
        val lines =
            jdbc
                .sql(
                    """
                    SELECT l.*, e.functional_currency FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id
                    WHERE l.entry_id IN (:ids) ORDER BY l.entry_id, l.line_no
                    """.trimIndent(),
                ).param("ids", ids)
                .query { rs, _ -> rs.uuid("entry_id") to mapLine(rs) }
                .list()
                .groupBy({ it.first }, { it.second })
        val entries =
            jdbc
                .sql("SELECT * FROM journal_entries WHERE id IN (:ids)")
                .param("ids", ids)
                .query { rs, _ ->
                    val id = rs.uuid("id")
                    JournalEntry(
                        id = EntryId(id),
                        entryDate = rs.localDate("entry_date"),
                        description = rs.getString("description"),
                        lines = lines.getValue(id),
                        functionalCurrency = Currency.getInstance(rs.getString("functional_currency")),
                        postedAt = rs.instant("posted_at"),
                        reference = rs.getString("reference"),
                        reversalOf = rs.uuidOrNull("reversal_of")?.let(::EntryId),
                    )
                }.list()
                .associateBy { it.id.value }
        return ids.mapNotNull(entries::get)
    }

    private fun mapLine(rs: ResultSet): JournalLine {
        val currency = Currency.getInstance(rs.getString("currency"))
        return JournalLine(
            accountId = AccountId(rs.uuid("account_id")),
            side = Side.valueOf(rs.getString("side")),
            amount = Money.of(rs.getBigDecimal("amount"), currency),
            functionalAmount = Money.of(rs.getBigDecimal("functional_amount"), Currency.getInstance(rs.getString("functional_currency"))),
            fxRate = rs.getBigDecimal("fx_rate").stripTrailingZeros(),
            memo = rs.getString("memo"),
        )
    }
}
