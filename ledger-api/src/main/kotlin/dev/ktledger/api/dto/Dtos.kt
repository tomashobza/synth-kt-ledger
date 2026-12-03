package dev.ktledger.api.dto

import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.AccountStatus
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.account.Side
import dev.ktledger.domain.balance.AccountBalance
import dev.ktledger.domain.balance.AccountStatement
import dev.ktledger.domain.balance.TrialBalance
import dev.ktledger.domain.fx.FxQuote
import dev.ktledger.domain.fx.FxRate
import dev.ktledger.domain.journal.JournalEntry
import dev.ktledger.domain.money.Money
import dev.ktledger.domain.period.AccountingPeriod
import dev.ktledger.domain.period.PeriodStatus
import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private const val CURRENCY_PATTERN = "^[A-Z]{3}$"

/** Amounts travel as strings so clients never round-trip money through binary floating point. */
data class MoneyDto(
    val amount: String,
    val currency: String,
) {
    companion object {
        fun of(money: Money) = MoneyDto(money.amount.toPlainString(), money.currency.currencyCode)
    }
}

data class CreateAccountRequest(
    @field:NotBlank @field:Size(max = 40)
    val code: String,
    @field:NotBlank @field:Size(max = Account.MAX_NAME_LENGTH)
    val name: String,
    val type: AccountType,
    @field:Pattern(regexp = CURRENCY_PATTERN, message = "must be an ISO 4217 code")
    val currency: String,
    val parentId: UUID? = null,
)

data class RenameAccountRequest(
    @field:NotBlank @field:Size(max = Account.MAX_NAME_LENGTH)
    val name: String,
)

data class AccountResponse(
    val id: UUID,
    val code: String,
    val name: String,
    val type: AccountType,
    val normalSide: Side,
    val currency: String,
    val status: AccountStatus,
    val parentId: UUID?,
    val version: Long,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        fun of(account: Account) =
            AccountResponse(
                account.id.value,
                account.code.value,
                account.name,
                account.type,
                account.type.normalSide,
                account.currency.currencyCode,
                account.status,
                account.parentId?.value,
                account.version,
                account.createdAt,
                account.updatedAt,
            )
    }
}

data class PostEntryRequest(
    val entryDate: LocalDate,
    @field:NotBlank @field:Size(max = 500)
    val description: String,
    @field:Size(max = 100)
    val reference: String? = null,
    @field:Size(min = 2, max = 500) @field:Valid
    val lines: List<LineRequest>,
)

data class LineRequest(
    val accountId: UUID,
    val side: Side,
    @field:DecimalMin(value = "0", inclusive = false)
    val amount: BigDecimal,
    @field:Pattern(regexp = CURRENCY_PATTERN, message = "must be an ISO 4217 code")
    val currency: String? = null,
    @field:Size(max = 200)
    val memo: String? = null,
)

data class ReverseEntryRequest(
    val entryDate: LocalDate? = null,
    @field:Size(max = 500)
    val description: String? = null,
)

data class LineResponse(
    val accountId: UUID,
    val side: Side,
    val amount: MoneyDto,
    val functionalAmount: MoneyDto,
    val fxRate: String,
    val memo: String?,
)

data class EntryResponse(
    val id: UUID,
    val entryDate: LocalDate,
    val description: String,
    val reference: String?,
    val reversalOf: UUID?,
    val postedAt: Instant,
    val totalDebit: MoneyDto,
    val totalCredit: MoneyDto,
    val lines: List<LineResponse>,
) {
    companion object {
        fun of(entry: JournalEntry) =
            EntryResponse(
                entry.id.value,
                entry.entryDate,
                entry.description,
                entry.reference,
                entry.reversalOf?.value,
                entry.postedAt,
                MoneyDto.of(entry.totalDebits()),
                MoneyDto.of(entry.totalCredits()),
                entry.lines.map {
                    LineResponse(
                        it.accountId.value,
                        it.side,
                        MoneyDto.of(it.amount),
                        MoneyDto.of(it.functionalAmount),
                        it.fxRate.toPlainString(),
                        it.memo,
                    )
                },
            )
    }
}

data class PageResponse<T>(
    val items: List<T>,
    val total: Long,
    val limit: Int,
    val offset: Long,
)

data class BalanceResponse(
    val accountId: UUID,
    val accountCode: String,
    val asOf: LocalDate,
    val balance: MoneyDto,
    val functionalBalance: MoneyDto,
    val debits: MoneyDto,
    val credits: MoneyDto,
) {
    companion object {
        fun of(balance: AccountBalance) =
            BalanceResponse(
                balance.account.id.value,
                balance.account.code.value,
                balance.asOf,
                MoneyDto.of(balance.balance),
                MoneyDto.of(balance.functionalBalance),
                MoneyDto.of(balance.totals.debit),
                MoneyDto.of(balance.totals.credit),
            )
    }
}

data class TrialBalanceRowResponse(
    val accountId: UUID,
    val code: String,
    val name: String,
    val type: AccountType,
    val debit: String,
    val credit: String,
    val nativeBalance: MoneyDto,
)

data class TrialBalanceResponse(
    val asOf: LocalDate,
    val currency: String,
    val rows: List<TrialBalanceRowResponse>,
    val totalDebit: String,
    val totalCredit: String,
    val balanced: Boolean,
) {
    companion object {
        fun of(trial: TrialBalance) =
            TrialBalanceResponse(
                trial.asOf,
                trial.currency.currencyCode,
                trial.rows.map {
                    TrialBalanceRowResponse(
                        it.account.id.value,
                        it.account.code.value,
                        it.account.name,
                        it.account.type,
                        it.debit.amount.toPlainString(),
                        it.credit.amount.toPlainString(),
                        MoneyDto.of(it.nativeBalance),
                    )
                },
                trial.totalDebit.amount.toPlainString(),
                trial.totalCredit.amount.toPlainString(),
                trial.isBalanced,
            )
    }
}

data class StatementLineResponse(
    val entryId: UUID,
    val entryDate: LocalDate,
    val description: String,
    val side: Side,
    val amount: String,
    val runningBalance: String,
    val memo: String?,
)

data class StatementResponse(
    val accountId: UUID,
    val currency: String,
    val from: LocalDate,
    val to: LocalDate,
    val opening: String,
    val closing: String,
    val lines: List<StatementLineResponse>,
) {
    companion object {
        fun of(statement: AccountStatement) =
            StatementResponse(
                statement.account.id.value,
                statement.account.currency.currencyCode,
                statement.from,
                statement.to,
                statement.opening.amount.toPlainString(),
                statement.closing.amount.toPlainString(),
                statement.lines.map {
                    StatementLineResponse(
                        it.entryId.value,
                        it.entryDate,
                        it.description,
                        it.side,
                        it.amount.amount.toPlainString(),
                        it.runningBalance.amount.toPlainString(),
                        it.memo,
                    )
                },
            )
    }
}

data class FxRateRequest(
    @field:Pattern(regexp = CURRENCY_PATTERN, message = "must be an ISO 4217 code")
    val base: String,
    @field:Pattern(regexp = CURRENCY_PATTERN, message = "must be an ISO 4217 code")
    val quote: String,
    @field:DecimalMin(value = "0", inclusive = false)
    val rate: BigDecimal,
    val effectiveDate: LocalDate,
)

data class FxRatesRequest(
    @field:Size(min = 1, max = 1000) @field:Valid
    val rates: List<FxRateRequest>,
)

data class FxRateResponse(
    val base: String,
    val quote: String,
    val rate: String,
    val effectiveDate: LocalDate,
) {
    companion object {
        fun of(
            rate: FxRate,
        ) = FxRateResponse(rate.base.currencyCode, rate.quote.currencyCode, rate.rate.toPlainString(), rate.effectiveDate)
    }
}

data class FxQuoteResponse(
    val from: String,
    val to: String,
    val rate: String,
    val effectiveDate: LocalDate,
    val path: List<String>,
) {
    companion object {
        fun of(quote: FxQuote) =
            FxQuoteResponse(
                quote.from.currencyCode,
                quote.to.currencyCode,
                quote.rate.toPlainString(),
                quote.effectiveDate,
                quote.path.map { it.currencyCode },
            )
    }
}

data class PeriodResponse(
    val period: String,
    val status: PeriodStatus,
    val firstDay: LocalDate,
    val lastDay: LocalDate,
    val closedAt: Instant?,
    val closingEntryId: UUID?,
    val version: Long,
) {
    companion object {
        fun of(period: AccountingPeriod) =
            PeriodResponse(
                period.period.toString(),
                period.status,
                period.firstDay,
                period.lastDay,
                period.closedAt,
                period.closingEntryId?.value,
                period.version,
            )
    }
}
