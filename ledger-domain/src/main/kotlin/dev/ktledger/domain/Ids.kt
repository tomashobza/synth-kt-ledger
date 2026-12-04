package dev.ktledger.domain

import java.util.UUID

@JvmInline
value class AccountId(
    val value: UUID,
) {
    override fun toString(): String = value.toString()

    companion object {
        fun random(): AccountId = AccountId(UUID.randomUUID())

        fun parse(text: String): AccountId = AccountId(UUID.fromString(text))
    }
}

@JvmInline
value class EntryId(
    val value: UUID,
) {
    override fun toString(): String = value.toString()

    companion object {
        fun random(): EntryId = EntryId(UUID.randomUUID())

        fun parse(text: String): EntryId = EntryId(UUID.fromString(text))
    }
}

// bench: 1796404202587
