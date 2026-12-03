package dev.ktledger.persistence.service

import dev.ktledger.domain.AccountNotPostableException
import dev.ktledger.domain.EntryAlreadyReversedException
import dev.ktledger.domain.EntryId
import dev.ktledger.domain.EntryNotFoundException
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.fx.FxRateBook
import dev.ktledger.domain.journal.JournalEntry
import dev.ktledger.domain.journal.JournalEntryDraft
import dev.ktledger.domain.journal.JournalEntryFactory
import dev.ktledger.domain.period.PeriodRules
import dev.ktledger.persistence.IdempotencyKeyReusedException
import dev.ktledger.persistence.LedgerProperties
import dev.ktledger.persistence.repository.AccountRepository
import dev.ktledger.persistence.repository.EntryPage
import dev.ktledger.persistence.repository.EntryQuery
import dev.ktledger.persistence.repository.FxRateRepository
import dev.ktledger.persistence.repository.IdempotencyRecord
import dev.ktledger.persistence.repository.IdempotencyRepository
import dev.ktledger.persistence.repository.JournalRepository
import dev.ktledger.persistence.repository.PeriodRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.util.HexFormat

/** [replayed] is true when an earlier request with the same idempotency key already created [entry]. */
data class PostingResult(
    val entry: JournalEntry,
    val replayed: Boolean,
)

@Service
@Transactional
class PostingService(
    private val accounts: AccountRepository,
    private val journal: JournalRepository,
    private val fxRates: FxRateRepository,
    private val periods: PeriodRepository,
    private val idempotency: IdempotencyRepository,
    private val properties: LedgerProperties,
    private val clock: Clock,
) {
    private val factory = JournalEntryFactory(properties.currency)

    fun post(
        draft: JournalEntryDraft,
        idempotencyKey: String? = null,
    ): PostingResult =
        idempotent(idempotencyKey, fingerprint(draft)) {
            PeriodRules.ensurePostable(periods.lockForPosting(YearMonth.from(draft.entryDate)), periods.latestClosed()?.period)
            val lineAccounts = accounts.findByIds(draft.lines.map { it.accountId }.toSet(), forShare = true)
            val currencies = lineAccounts.values.map { it.currency }.toSet() + properties.currency
            val book = FxRateBook(fxRates.findInvolving(currencies, draft.entryDate), properties.currency, properties.fxMaxAgeDays)
            factory.create(EntryId.random(), draft, lineAccounts::get, book, clock.instant()).also(journal::insert)
        }

    fun reverse(
        id: EntryId,
        entryDate: LocalDate? = null,
        description: String? = null,
        idempotencyKey: String? = null,
    ): PostingResult =
        idempotent(idempotencyKey, sha256("reverse|$id|$entryDate|$description")) {
            val original = journal.findById(id) ?: throw EntryNotFoundException(id.toString())
            if (journal.findReversalOf(id) != null) throw EntryAlreadyReversedException(id.toString())
            val date = entryDate ?: LocalDate.now(clock)
            PeriodRules.ensurePostable(periods.lockForPosting(YearMonth.from(date)), periods.latestClosed()?.period)
            val lineAccounts = accounts.findByIds(original.lines.map { it.accountId }.toSet(), forShare = true)
            lineAccounts.values.firstOrNull { !it.isActive }?.let {
                throw AccountNotPostableException(it.code.value, "account is closed")
            }
            val reversal =
                if (description.isNullOrBlank()) {
                    original.reversal(EntryId.random(), date, clock.instant())
                } else {
                    original.reversal(EntryId.random(), date, clock.instant(), description.trim())
                }
            reversal.also(journal::insert)
        }

    @Transactional(readOnly = true)
    fun get(id: EntryId): JournalEntry = journal.findById(id) ?: throw EntryNotFoundException(id.toString())

    @Transactional(readOnly = true)
    fun reversalOf(id: EntryId): JournalEntry? = journal.findReversalOf(id)

    @Transactional(readOnly = true)
    fun find(query: EntryQuery): EntryPage {
        if (query.limit !in 1..MAX_PAGE_SIZE) throw ValidationException("limit must be between 1 and $MAX_PAGE_SIZE")
        if (query.offset < 0) throw ValidationException("offset must not be negative")
        if (query.from != null && query.to != null && query.from.isAfter(query.to)) {
            throw ValidationException("from must not be after to")
        }
        return journal.find(query)
    }

    private fun idempotent(
        key: String?,
        requestHash: String,
        action: () -> JournalEntry,
    ): PostingResult {
        if (key == null) return PostingResult(action(), replayed = false)
        if (key.isBlank() || key.length > MAX_KEY_LENGTH) {
            throw ValidationException("Idempotency key must be 1-$MAX_KEY_LENGTH characters")
        }
        idempotency.lock(key)
        idempotency.find(key)?.let { existing ->
            if (existing.requestHash != requestHash) throw IdempotencyKeyReusedException(key)
            return PostingResult(get(existing.entryId), replayed = true)
        }
        val entry = action()
        idempotency.insert(IdempotencyRecord(key, requestHash, entry.id), clock.instant())
        return PostingResult(entry, replayed = false)
    }

    private fun fingerprint(draft: JournalEntryDraft): String =
        sha256(
            buildString {
                append(draft.entryDate)
                    .append('|')
                    .append(draft.description)
                    .append('|')
                    .append(draft.reference)
                for (line in draft.lines) {
                    append('|')
                        .append(line.accountId)
                        .append(':')
                        .append(line.side)
                        .append(':')
                    append(line.amount.stripTrailingZeros().toPlainString()).append(':')
                    append(line.currency?.currencyCode).append(':').append(line.memo)
                }
            },
        )

    private fun sha256(text: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))

    companion object {
        const val MAX_PAGE_SIZE = 500
        const val MAX_KEY_LENGTH = 255
    }
}
