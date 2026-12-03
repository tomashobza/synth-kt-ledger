package dev.ktledger.domain.account

import dev.ktledger.domain.AccountId
import dev.ktledger.domain.AccountStateException
import dev.ktledger.domain.ValidationException
import java.time.Instant
import java.util.Currency

enum class Side {
    DEBIT,
    CREDIT,
    ;

    fun opposite(): Side = if (this == DEBIT) CREDIT else DEBIT
}

enum class AccountType(
    val normalSide: Side,
    /** Temporary accounts are zeroed into retained earnings when a period is closed. */
    val temporary: Boolean,
) {
    ASSET(Side.DEBIT, false),
    LIABILITY(Side.CREDIT, false),
    EQUITY(Side.CREDIT, false),
    INCOME(Side.CREDIT, true),
    EXPENSE(Side.DEBIT, true),
}

enum class AccountStatus { ACTIVE, CLOSED }

@JvmInline
value class AccountCode(
    val value: String,
) {
    init {
        if (!PATTERN.matches(value)) {
            throw ValidationException("Account code '$value' must be 3-10 digits, optionally followed by '-' separated segments")
        }
    }

    override fun toString(): String = value

    private companion object {
        val PATTERN = Regex("^[0-9]{3,10}(-[0-9A-Z]{1,10}){0,3}$")
    }
}

data class Account(
    val id: AccountId,
    val code: AccountCode,
    val name: String,
    val type: AccountType,
    val currency: Currency,
    val status: AccountStatus = AccountStatus.ACTIVE,
    val parentId: AccountId? = null,
    val version: Long = 0,
    val createdAt: Instant,
    val updatedAt: Instant = createdAt,
) {
    init {
        validateName(name)
        if (parentId == id) throw ValidationException("Account cannot be its own parent")
    }

    val isActive: Boolean get() = status == AccountStatus.ACTIVE

    fun rename(
        newName: String,
        at: Instant,
    ): Account {
        if (!isActive) throw AccountStateException("Closed account $code cannot be renamed")
        return copy(name = newName.trim(), updatedAt = at)
    }

    /** Closing requires a zero balance so no value silently disappears from the books. */
    fun close(
        balanceIsZero: Boolean,
        at: Instant,
    ): Account {
        if (!isActive) throw AccountStateException("Account $code is already closed")
        if (!balanceIsZero) throw AccountStateException("Account $code has a non-zero balance and cannot be closed")
        return copy(status = AccountStatus.CLOSED, updatedAt = at)
    }

    fun reopen(at: Instant): Account {
        if (isActive) throw AccountStateException("Account $code is not closed")
        return copy(status = AccountStatus.ACTIVE, updatedAt = at)
    }

    companion object {
        const val MAX_NAME_LENGTH = 200

        fun validateName(name: String) {
            if (name.isBlank()) throw ValidationException("Account name must not be blank")
            if (name.length > MAX_NAME_LENGTH) throw ValidationException("Account name must be at most $MAX_NAME_LENGTH characters")
        }
    }
}

/**
 * Rules that span several accounts: parent/child typing and cycle prevention in the chart of accounts.
 */
object ChartOfAccountsRules {
    fun validateParent(
        child: Account,
        parent: Account?,
        lookup: (AccountId) -> Account?,
    ) {
        if (child.parentId == null) return
        val actualParent = parent ?: throw ValidationException("Parent account ${child.parentId} does not exist")
        if (actualParent.type != child.type) {
            throw ValidationException("Parent account ${actualParent.code} is ${actualParent.type} but child is ${child.type}")
        }
        if (!actualParent.isActive) throw ValidationException("Parent account ${actualParent.code} is closed")
        val seen = mutableSetOf(child.id)
        var cursor: Account? = actualParent
        while (cursor != null) {
            if (!seen.add(cursor.id)) throw ValidationException("Account hierarchy would contain a cycle at ${cursor.code}")
            cursor = cursor.parentId?.let(lookup)
        }
    }
}
