package dev.ktledger.domain.fx

import dev.ktledger.domain.FxRateNotFoundException
import dev.ktledger.domain.FxRateStaleException
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.money.Money
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Currency

/** 1 unit of [base] buys [rate] units of [quote], from [effectiveDate] until superseded. */
data class FxRate(
    val base: Currency,
    val quote: Currency,
    val rate: BigDecimal,
    val effectiveDate: LocalDate,
) {
    init {
        if (base == quote) throw ValidationException("FX rate base and quote must differ (${base.currencyCode})")
        if (rate.signum() <= 0) throw ValidationException("FX rate ${base.currencyCode}/${quote.currencyCode} must be positive")
        if (rate.precision() - rate.scale() > MAX_INTEGER_DIGITS) {
            throw ValidationException("FX rate ${rate.toPlainString()} is out of range")
        }
    }

    companion object {
        private const val MAX_INTEGER_DIGITS = 12
    }
}

/** How a conversion rate was obtained; kept so postings can be audited later. */
data class FxQuote(
    val from: Currency,
    val to: Currency,
    val rate: BigDecimal,
    val effectiveDate: LocalDate,
    val path: List<Currency>,
)

/**
 * Immutable set of historical rates. Lookups use the latest rate effective on or before the
 * requested date, try the inverse pair, and finally triangulate through [pivot].
 */
class FxRateBook(
    rates: Collection<FxRate>,
    private val pivot: Currency? = null,
    /** Rates older than this many days are rejected; null disables the staleness check. */
    private val maxAgeDays: Long? = null,
) {
    private val byPair: Map<Pair<Currency, Currency>, List<FxRate>> =
        rates.groupBy { it.base to it.quote }.mapValues { (_, list) -> list.sortedByDescending { it.effectiveDate } }

    val size: Int = rates.size

    fun quote(
        from: Currency,
        to: Currency,
        on: LocalDate,
    ): FxQuote {
        if (from == to) return FxQuote(from, to, BigDecimal.ONE, on, listOf(from))
        val quote =
            direct(from, to, on)
                ?: triangulated(from, to, on)
                ?: throw FxRateNotFoundException(from.currencyCode, to.currencyCode, on.toString())
        if (maxAgeDays != null && ChronoUnit.DAYS.between(quote.effectiveDate, on) > maxAgeDays) {
            throw FxRateStaleException(from.currencyCode, to.currencyCode, quote.effectiveDate.toString(), on.toString())
        }
        return quote
    }

    fun convert(
        money: Money,
        to: Currency,
        on: LocalDate,
    ): Money = if (money.currency == to) money else Money.of(money.amount.multiply(quote(money.currency, to, on).rate), to)

    private fun latest(
        from: Currency,
        to: Currency,
        on: LocalDate,
    ): FxRate? = byPair[from to to]?.firstOrNull { !it.effectiveDate.isAfter(on) }

    private fun direct(
        from: Currency,
        to: Currency,
        on: LocalDate,
    ): FxQuote? {
        latest(from, to, on)?.let { return FxQuote(from, to, it.rate, it.effectiveDate, listOf(from, to)) }
        return latest(to, from, on)?.let {
            FxQuote(from, to, BigDecimal.ONE.divide(it.rate, PRECISION), it.effectiveDate, listOf(from, to))
        }
    }

    private fun triangulated(
        from: Currency,
        to: Currency,
        on: LocalDate,
    ): FxQuote? {
        val via = pivot?.takeIf { it != from && it != to } ?: return null
        val first = direct(from, via, on) ?: return null
        val second = direct(via, to, on) ?: return null
        val effective = minOf(first.effectiveDate, second.effectiveDate)
        return FxQuote(from, to, first.rate.multiply(second.rate, PRECISION), effective, listOf(from, via, to))
    }

    private companion object {
        val PRECISION = MathContext(Money.DIVISION_SCALE + 6, RoundingMode.HALF_EVEN)
    }
}
