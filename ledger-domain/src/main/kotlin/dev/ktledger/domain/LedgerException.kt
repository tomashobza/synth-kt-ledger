package dev.ktledger.domain

/**
 * Base type for every rule violation the domain can report. [code] is stable and machine readable;
 * the API maps it to a problem+json `type`.
 */
abstract class LedgerException(
    val code: String,
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class ValidationException(
    val violations: List<String>,
    cause: Throwable? = null,
) : LedgerException("validation-failed", violations.joinToString("; "), cause) {
    constructor(violation: String, cause: Throwable? = null) : this(listOf(violation), cause)
}

class CurrencyMismatchException(
    expected: String,
    actual: String,
) : LedgerException("currency-mismatch", "Currency mismatch: expected $expected but got $actual")

class UnbalancedEntryException(
    val debits: String,
    val credits: String,
) : LedgerException("unbalanced-entry", "Journal entry is not balanced: debits $debits != credits $credits")

class AccountNotFoundException(
    val reference: String,
) : LedgerException("account-not-found", "Account $reference does not exist")

class AccountNotPostableException(
    accountCode: String,
    reason: String,
) : LedgerException("account-not-postable", "Account $accountCode cannot receive postings: $reason")

class AccountStateException(
    message: String,
) : LedgerException("account-state", message)

class PeriodClosedException(
    val period: String,
) : LedgerException("period-closed", "Accounting period $period is closed")

class PeriodCloseException(
    message: String,
) : LedgerException("period-close-rejected", message)

class FxRateNotFoundException(
    from: String,
    to: String,
    date: String,
) : LedgerException("fx-rate-not-found", "No FX rate from $from to $to effective on or before $date")

class FxRateStaleException(
    from: String,
    to: String,
    effective: String,
    date: String,
) : LedgerException("fx-rate-stale", "FX rate $from/$to from $effective is too old to use on $date")

class EntryNotFoundException(
    val reference: String,
) : LedgerException("entry-not-found", "Journal entry $reference does not exist")

class EntryAlreadyReversedException(
    val reference: String,
    cause: Throwable? = null,
) : LedgerException("entry-already-reversed", "Journal entry $reference has already been reversed", cause)
