package dev.ktledger.domain.journal

import dev.ktledger.domain.AccountId
import dev.ktledger.domain.account.Side
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Currency

/** Unvalidated input for a journal entry, as received from a client. */
data class JournalEntryDraft(
    val entryDate: LocalDate,
    val description: String,
    val lines: List<LineDraft>,
    val reference: String? = null,
) {
    companion object {
        const val MAX_DESCRIPTION_LENGTH = 500
        const val MAX_REFERENCE_LENGTH = 100
        const val MAX_MEMO_LENGTH = 200
        const val MAX_LINES = 500
    }
}

data class LineDraft(
    val accountId: AccountId,
    val side: Side,
    val amount: BigDecimal,
    /** Optional; when given it must equal the account currency, guarding against client mix-ups. */
    val currency: Currency? = null,
    val memo: String? = null,
)
