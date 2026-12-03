package dev.ktledger.persistence

import dev.ktledger.domain.LedgerException

class AccountCodeTakenException(
    code: String,
    cause: Throwable? = null,
) : LedgerException("account-code-taken", "Account code $code is already in use", cause)

class VersionConflictException(
    what: String,
    expected: Long,
    actual: Long?,
) : LedgerException(
        "version-conflict",
        "$what was modified concurrently: expected version $expected but found ${actual ?: "none"}",
    )

class IdempotencyKeyReusedException(
    key: String,
) : LedgerException("idempotency-key-reused", "Idempotency key '$key' was already used for a different request")
