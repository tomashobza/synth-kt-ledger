package dev.ktledger.persistence.service

import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.fx.FxQuote
import dev.ktledger.domain.fx.FxRate
import dev.ktledger.domain.fx.FxRateBook
import dev.ktledger.persistence.LedgerProperties
import dev.ktledger.persistence.repository.FxRateRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.util.Currency

@Service
@Transactional
class FxRateService(
    private val rates: FxRateRepository,
    private val properties: LedgerProperties,
    private val clock: Clock,
) {
    fun upsert(batch: List<FxRate>): List<FxRate> {
        if (batch.isEmpty()) throw ValidationException("At least one rate is required")
        if (batch.size > MAX_BATCH) throw ValidationException("At most $MAX_BATCH rates per request")
        val duplicates = batch.groupBy { Triple(it.base, it.quote, it.effectiveDate) }.filterValues { it.size > 1 }.keys
        if (duplicates.isNotEmpty()) {
            throw ValidationException(duplicates.map { "duplicate rate ${it.first}/${it.second} on ${it.third}" })
        }
        rates.upsert(batch, clock.instant())
        return batch
    }

    @Transactional(readOnly = true)
    fun list(
        base: Currency? = null,
        quote: Currency? = null,
    ): List<FxRate> = rates.findAll(base, quote)

    @Transactional(readOnly = true)
    fun quote(
        from: Currency,
        to: Currency,
        on: LocalDate,
    ): FxQuote {
        val book = FxRateBook(rates.findInvolving(setOf(from, to, properties.currency), on), properties.currency, properties.fxMaxAgeDays)
        return book.quote(from, to, on)
    }

    companion object {
        const val MAX_BATCH = 1_000
    }
}
