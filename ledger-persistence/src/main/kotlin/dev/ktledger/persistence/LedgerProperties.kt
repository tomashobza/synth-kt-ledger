package dev.ktledger.persistence

import dev.ktledger.domain.money.Money
import org.springframework.boot.context.properties.ConfigurationProperties
import java.util.Currency

@ConfigurationProperties("ledger")
data class LedgerProperties(
    /** Currency every entry must balance in and reports are expressed in. */
    val functionalCurrency: String = "USD",
    /** Equity account that income and expense are closed into at period end. */
    val retainedEarningsAccountCode: String = "3900",
    /** Reject FX rates older than this; null accepts any age. */
    val fxMaxAgeDays: Long? = null,
) {
    val currency: Currency get() = Money.currency(functionalCurrency)
}
