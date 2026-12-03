package dev.ktledger.persistence.repository

import dev.ktledger.domain.AccountId
import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.AccountCode
import dev.ktledger.domain.account.AccountStatus
import dev.ktledger.domain.account.AccountType
import dev.ktledger.persistence.AccountCodeTakenException
import dev.ktledger.persistence.VersionConflictException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.Currency

data class AccountFilter(
    val type: AccountType? = null,
    val status: AccountStatus? = null,
    val parentId: AccountId? = null,
)

@Repository
class AccountRepository(
    private val jdbc: JdbcClient,
) {
    fun insert(account: Account): Account {
        try {
            jdbc
                .sql(
                    """
                    INSERT INTO accounts (id, code, name, type, currency, status, parent_id, version, created_at, updated_at)
                    VALUES (:id, :code, :name, :type, :currency, :status, :parentId, 0, :createdAt, :updatedAt)
                    """.trimIndent(),
                ).param("id", account.id.value)
                .param("code", account.code.value)
                .param("name", account.name)
                .param("type", account.type.name)
                .param("currency", account.currency.currencyCode)
                .param("status", account.status.name)
                .param("parentId", account.parentId?.value)
                .param("createdAt", account.createdAt.toDb())
                .param("updatedAt", account.updatedAt.toDb())
                .update()
        } catch (e: DuplicateKeyException) {
            throw AccountCodeTakenException(account.code.value, e)
        }
        return account.copy(version = 0)
    }

    /**
     * Writes [account] only if the stored row still has [Account.version]; returns the account with
     * the incremented version. Callers re-read and retry or surface the conflict.
     */
    fun update(account: Account): Account {
        val updated =
            jdbc
                .sql(
                    """
                    UPDATE accounts SET name = :name, status = :status, parent_id = :parentId, updated_at = :updatedAt,
                        version = version + 1
                    WHERE id = :id AND version = :version
                    """.trimIndent(),
                ).param("id", account.id.value)
                .param("name", account.name)
                .param("status", account.status.name)
                .param("parentId", account.parentId?.value)
                .param("updatedAt", account.updatedAt.toDb())
                .param("version", account.version)
                .update()
        if (updated == 0) throw VersionConflictException("Account ${account.code}", account.version, findById(account.id)?.version)
        return account.copy(version = account.version + 1)
    }

    fun findById(id: AccountId): Account? =
        jdbc
            .sql("SELECT * FROM accounts WHERE id = :id")
            .param("id", id.value)
            .query(MAPPER)
            .optional()
            .orElse(null)

    /** Row-locks the account until commit; used before decisions that depend on its balance. */
    fun lockForUpdate(id: AccountId): Account? =
        jdbc
            .sql("SELECT * FROM accounts WHERE id = :id FOR UPDATE")
            .param("id", id.value)
            .query(MAPPER)
            .optional()
            .orElse(null)

    fun findByCode(code: AccountCode): Account? =
        jdbc
            .sql("SELECT * FROM accounts WHERE code = :code")
            .param("code", code.value)
            .query(MAPPER)
            .optional()
            .orElse(null)

    /**
     * With [forShare] the rows stay share-locked until commit, which blocks a concurrent close of an
     * account while an entry is being posted to it.
     */
    fun findByIds(
        ids: Collection<AccountId>,
        forShare: Boolean = false,
    ): Map<AccountId, Account> {
        if (ids.isEmpty()) return emptyMap()
        return jdbc
            .sql("SELECT * FROM accounts WHERE id IN (:ids) ORDER BY id" + if (forShare) " FOR SHARE" else "")
            .param("ids", ids.map { it.value })
            .query(MAPPER)
            .list()
            .associateBy { it.id }
    }

    fun findAll(filter: AccountFilter = AccountFilter()): List<Account> =
        jdbc
            .sql(
                """
                SELECT * FROM accounts
                WHERE (CAST(:type AS VARCHAR) IS NULL OR type = :type)
                  AND (CAST(:status AS VARCHAR) IS NULL OR status = :status)
                  AND (CAST(:parentId AS UUID) IS NULL OR parent_id = :parentId)
                ORDER BY code
                """.trimIndent(),
            ).param("type", filter.type?.name)
            .param("status", filter.status?.name)
            .param("parentId", filter.parentId?.value)
            .query(MAPPER)
            .list()

    fun hasChildren(id: AccountId): Boolean =
        jdbc
            .sql("SELECT EXISTS (SELECT 1 FROM accounts WHERE parent_id = :id AND status = 'ACTIVE')")
            .param("id", id.value)
            .query(Boolean::class.java)
            .single()

    private companion object {
        val MAPPER =
            RowMapper { rs, _ ->
                Account(
                    id = AccountId(rs.uuid("id")),
                    code = AccountCode(rs.getString("code")),
                    name = rs.getString("name"),
                    type = AccountType.valueOf(rs.getString("type")),
                    currency = Currency.getInstance(rs.getString("currency")),
                    status = AccountStatus.valueOf(rs.getString("status")),
                    parentId = rs.uuidOrNull("parent_id")?.let(::AccountId),
                    version = rs.getLong("version"),
                    createdAt = rs.instant("created_at"),
                    updatedAt = rs.instant("updated_at"),
                )
            }
    }
}
