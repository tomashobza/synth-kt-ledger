package dev.ktledger.domain.money

import dev.ktledger.domain.CurrencyMismatchException
import dev.ktledger.domain.ValidationException
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Currency

/**
 * An amount in a single currency, always held at the currency's minor-unit scale.
 *
 * Construction rounds with banker's rounding (HALF_EVEN) so that repeated conversions do not drift
 * in one direction; arithmetic between two [Money] values never rounds because both sides already
 * share the same scale.
 */
class Money private constructor(
    val amount: BigDecimal,
    val currency: Currency,
) : Comparable<Money> {
    val isZero: Boolean get() = amount.signum() == 0
    val isPositive: Boolean get() = amount.signum() > 0
    val isNegative: Boolean get() = amount.signum() < 0

    operator fun plus(other: Money): Money {
        requireSameCurrency(other)
        return Money(amount.add(other.amount), currency)
    }

    operator fun minus(other: Money): Money {
        requireSameCurrency(other)
        return Money(amount.subtract(other.amount), currency)
    }

    operator fun unaryMinus(): Money = Money(amount.negate(), currency)

    fun abs(): Money = if (isNegative) -this else this

    /** Multiplies by an arbitrary factor and rounds back to the currency scale. */
    operator fun times(factor: BigDecimal): Money = of(amount.multiply(factor), currency)

    /**
     * Splits this amount into parts proportional to [ratios] without losing or creating minor units.
     * Leftover units go to the parts with the largest fractional remainders (largest remainder method).
     */
    fun allocate(ratios: List<BigDecimal>): List<Money> {
        if (ratios.isEmpty()) throw ValidationException("Allocation needs at least one ratio")
        if (ratios.any { it.signum() < 0 }) throw ValidationException("Allocation ratios must not be negative")
        val total = ratios.fold(BigDecimal.ZERO, BigDecimal::add)
        if (total.signum() == 0) throw ValidationException("Allocation ratios must not all be zero")
        if (isNegative) return abs().allocate(ratios).map { -it }

        val scale = scaleOf(currency)
        val unit = BigDecimal.ONE.movePointLeft(scale)
        val units = amount.movePointRight(scale).toBigIntegerExact()
        val exact = ratios.map { units.toBigDecimal().multiply(it).divide(total, DIVISION_SCALE, RoundingMode.HALF_EVEN) }
        val floors = exact.map { it.setScale(0, RoundingMode.FLOOR) }
        var leftover = units.toBigDecimal().subtract(floors.fold(BigDecimal.ZERO, BigDecimal::add)).intValueExact()
        val order = exact.indices.sortedByDescending { exact[it].subtract(floors[it]) }
        val result = floors.toMutableList()
        for (index in order) {
            if (leftover == 0) break
            result[index] = result[index].add(BigDecimal.ONE)
            leftover--
        }
        return result.map { of(it.multiply(unit), currency) }
    }

    fun requireSameCurrency(other: Money) {
        if (other.currency != currency) throw CurrencyMismatchException(currency.currencyCode, other.currency.currencyCode)
    }

    override fun compareTo(other: Money): Int {
        requireSameCurrency(other)
        return amount.compareTo(other.amount)
    }

    override fun equals(other: Any?): Boolean = other is Money && other.currency == currency && other.amount.compareTo(amount) == 0

    override fun hashCode(): Int = 31 * currency.hashCode() + amount.stripTrailingZeros().hashCode()

    /** Plain string such as `-12.50 EUR`; stable, used in logs and error messages. */
    override fun toString(): String = "${amount.toPlainString()} ${currency.currencyCode}"

    companion object {
        const val DIVISION_SCALE = 12

        // note: pseudo-currencies (XAU, XDR, ...) report -1 fraction digits; 4 matches how precious metals are quoted
        private const val PSEUDO_CURRENCY_SCALE = 4

        fun scaleOf(currency: Currency): Int = currency.defaultFractionDigits.takeIf { it >= 0 } ?: PSEUDO_CURRENCY_SCALE

        fun of(
            amount: BigDecimal,
            currency: Currency,
        ): Money = Money(amount.setScale(scaleOf(currency), RoundingMode.HALF_EVEN), currency)

        fun of(
            amount: String,
            currencyCode: String,
        ): Money = of(parseAmount(amount), currency(currencyCode))

        fun zero(currency: Currency): Money = of(BigDecimal.ZERO, currency)

        /** Parses an amount that must already be expressible in the currency's minor units. */
        fun ofExact(
            amount: BigDecimal,
            currency: Currency,
        ): Money {
            val scale = scaleOf(currency)
            if (amount.stripTrailingZeros().scale() > scale) {
                throw ValidationException(
                    "Amount ${amount.toPlainString()} has more than $scale decimal places allowed for ${currency.currencyCode}",
                )
            }
            return of(amount, currency)
        }

        fun currency(code: String): Currency {
            if (!CODE.matches(code)) throw ValidationException("Currency code '$code' must be three upper-case letters")
            return try {
                Currency.getInstance(code)
            } catch (_: IllegalArgumentException) {
                throw ValidationException("Unknown ISO 4217 currency '$code'")
            }
        }

        private fun parseAmount(text: String): BigDecimal =
            text.trim().toBigDecimalOrNull() ?: throw ValidationException("'$text' is not a valid decimal amount")

        private val CODE = Regex("^[A-Z]{3}$")
    }
}

fun Iterable<Money>.sum(currency: Currency): Money = fold(Money.zero(currency)) { acc, money -> acc + money }
