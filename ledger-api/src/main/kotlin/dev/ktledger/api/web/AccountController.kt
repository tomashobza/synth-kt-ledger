package dev.ktledger.api.web

import dev.ktledger.api.csv.CsvReader
import dev.ktledger.api.dto.AccountResponse
import dev.ktledger.api.dto.BalanceResponse
import dev.ktledger.api.dto.CreateAccountRequest
import dev.ktledger.api.dto.RenameAccountRequest
import dev.ktledger.api.dto.StatementResponse
import dev.ktledger.domain.AccountId
import dev.ktledger.domain.ValidationException
import dev.ktledger.domain.account.Account
import dev.ktledger.domain.account.AccountCode
import dev.ktledger.domain.account.AccountStatus
import dev.ktledger.domain.account.AccountType
import dev.ktledger.domain.money.Money
import dev.ktledger.persistence.repository.AccountFilter
import dev.ktledger.persistence.service.AccountService
import dev.ktledger.persistence.service.BalanceService
import dev.ktledger.persistence.service.ChartRow
import dev.ktledger.persistence.service.NewAccount
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.support.ServletUriComponentsBuilder
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

@RestController
@RequestMapping("/api/v1/accounts")
@Tag(name = "Accounts")
class AccountController(
    private val accounts: AccountService,
    private val balances: BalanceService,
    private val clock: Clock,
) {
    @PostMapping
    @Operation(summary = "Create an account in the chart of accounts")
    fun create(
        @Valid @RequestBody request: CreateAccountRequest,
    ): ResponseEntity<AccountResponse> {
        val account =
            accounts.create(
                NewAccount(
                    AccountCode(request.code),
                    request.name,
                    request.type,
                    Money.currency(request.currency),
                    request.parentId?.let(::AccountId),
                ),
            )
        val location =
            ServletUriComponentsBuilder
                .fromCurrentRequest()
                .path("/{id}")
                .buildAndExpand(account.id.value)
                .toUri()
        return ResponseEntity.created(location).withVersion(account)
    }

    @PostMapping("/import", consumes = ["text/csv"])
    @Operation(summary = "Import a chart of accounts from CSV (code,name,type,currency,parent_code); all rows or none")
    fun import(
        @RequestBody csv: String,
    ): ResponseEntity<List<AccountResponse>> {
        val rows = CsvReader.parse(csv)
        if (rows.isEmpty() || rows.first().map { it.trim().lowercase() } != IMPORT_HEADER) {
            throw ValidationException("CSV must start with the header ${IMPORT_HEADER.joinToString(",")}")
        }
        val chart =
            rows.drop(1).mapIndexed { index, cells ->
                if (cells.size != IMPORT_HEADER.size) {
                    throw ValidationException("row ${index + 1}: expected ${IMPORT_HEADER.size} columns but found ${cells.size}")
                }
                val cell = IMPORT_HEADER.zip(cells.map(String::trim)).toMap()
                val type = cell.getValue("type")
                ChartRow(
                    code = AccountCode(cell.getValue("code")),
                    name = cell.getValue("name"),
                    type =
                        AccountType.entries.firstOrNull { it.name == type.uppercase() }
                            ?: throw ValidationException("row ${index + 1}: unknown account type '$type'"),
                    currency = Money.currency(cell.getValue("currency")),
                    parentCode = cell.getValue("parent_code").ifEmpty { null }?.let(::AccountCode),
                )
            }
        return ResponseEntity.status(HttpStatus.CREATED).body(accounts.importChart(chart).map(AccountResponse::of))
    }

    @GetMapping
    @Operation(summary = "List accounts ordered by code")
    fun list(
        @RequestParam(required = false) type: AccountType?,
        @RequestParam(required = false) status: AccountStatus?,
        @RequestParam(required = false) parentId: UUID?,
    ): List<AccountResponse> = accounts.list(AccountFilter(type, status, parentId?.let(::AccountId))).map(AccountResponse::of)

    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): ResponseEntity<AccountResponse> = ResponseEntity.ok().withVersion(accounts.get(AccountId(id)))

    @GetMapping("/by-code/{code}")
    fun getByCode(
        @PathVariable code: String,
    ): ResponseEntity<AccountResponse> = ResponseEntity.ok().withVersion(accounts.getByCode(AccountCode(code)))

    @PatchMapping("/{id}")
    @Operation(summary = "Rename an account; send If-Match with the ETag to avoid lost updates")
    fun rename(
        @PathVariable id: UUID,
        @Valid @RequestBody request: RenameAccountRequest,
        @RequestHeader(HttpHeaders.IF_MATCH, required = false) ifMatch: String?,
    ): ResponseEntity<AccountResponse> =
        ResponseEntity.ok().withVersion(accounts.rename(AccountId(id), request.name, Versioning.parseIfMatch(ifMatch)))

    @PostMapping("/{id}/close")
    @Operation(summary = "Close an account with a zero balance")
    fun close(
        @PathVariable id: UUID,
        @RequestHeader(HttpHeaders.IF_MATCH, required = false) ifMatch: String?,
    ): ResponseEntity<AccountResponse> = ResponseEntity.ok().withVersion(accounts.close(AccountId(id), Versioning.parseIfMatch(ifMatch)))

    @PostMapping("/{id}/reopen")
    fun reopen(
        @PathVariable id: UUID,
        @RequestHeader(HttpHeaders.IF_MATCH, required = false) ifMatch: String?,
    ): ResponseEntity<AccountResponse> = ResponseEntity.ok().withVersion(accounts.reopen(AccountId(id), Versioning.parseIfMatch(ifMatch)))

    @GetMapping("/{id}/balance")
    @Operation(summary = "Balance as of a date (defaults to today), positive on the account's normal side")
    fun balance(
        @PathVariable id: UUID,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) asOf: LocalDate?,
    ): BalanceResponse = BalanceResponse.of(balances.balance(AccountId(id), asOf ?: LocalDate.now(clock)))

    @GetMapping("/{id}/statement")
    @Operation(summary = "Account activity with opening and running balances")
    fun statement(
        @PathVariable id: UUID,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): StatementResponse = StatementResponse.of(balances.statement(AccountId(id), from, to))

    private fun ResponseEntity.BodyBuilder.withVersion(account: Account): ResponseEntity<AccountResponse> =
        eTag(Versioning.etag(account.version)).body(AccountResponse.of(account))

    private companion object {
        val IMPORT_HEADER = listOf("code", "name", "type", "currency", "parent_code")
    }
}
