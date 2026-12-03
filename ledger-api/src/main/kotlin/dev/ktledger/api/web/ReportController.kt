package dev.ktledger.api.web

import dev.ktledger.api.csv.CsvWriter
import dev.ktledger.api.dto.TrialBalanceResponse
import dev.ktledger.domain.AccountId
import dev.ktledger.domain.ValidationException
import dev.ktledger.persistence.repository.EntryQuery
import dev.ktledger.persistence.service.AccountService
import dev.ktledger.persistence.service.BalanceService
import dev.ktledger.persistence.service.PostingService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody
import java.io.OutputStreamWriter
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

@RestController
@RequestMapping("/api/v1/reports")
@Tag(name = "Reports")
class ReportController(
    private val balances: BalanceService,
    private val postings: PostingService,
    private val accounts: AccountService,
    private val clock: Clock,
) {
    @GetMapping("/trial-balance")
    @Operation(summary = "Trial balance in the functional currency as of a date")
    fun trialBalance(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) asOf: LocalDate?,
        @RequestParam(defaultValue = "false") includeZero: Boolean,
    ): TrialBalanceResponse = TrialBalanceResponse.of(balances.trialBalance(asOf ?: LocalDate.now(clock), includeZero))

    @GetMapping("/trial-balance.csv", produces = [CSV])
    @Operation(summary = "Trial balance as CSV")
    fun trialBalanceCsv(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) asOf: LocalDate?,
        @RequestParam(defaultValue = "false") includeZero: Boolean,
    ): ResponseEntity<StreamingResponseBody> {
        val date = asOf ?: LocalDate.now(clock)
        val trial = balances.trialBalance(date, includeZero)
        return csv("trial-balance-$date.csv") { out ->
            out.row("code", "name", "type", "debit", "credit", "native_balance", "native_currency")
            for (row in trial.rows) {
                out.row(
                    row.account.code.value,
                    row.account.name,
                    row.account.type.name,
                    row.debit.amount,
                    row.credit.amount,
                    row.nativeBalance.amount,
                    row.nativeBalance.currency.currencyCode,
                )
            }
            out.row("TOTAL", null, null, trial.totalDebit.amount, trial.totalCredit.amount, null, trial.currency.currencyCode)
        }
    }

    @GetMapping("/journal.csv", produces = [CSV])
    @Operation(summary = "All journal lines in a date range as CSV, one row per line")
    fun journalCsv(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
        @RequestParam(required = false) accountId: UUID?,
    ): ResponseEntity<StreamingResponseBody> {
        if (from.isAfter(to)) throw ValidationException("from must not be after to")
        val codes = accounts.list().associate { it.id to it.code.value }
        val filter = accountId?.let(::AccountId)
        return csv("journal-$from-$to.csv") { out ->
            out.row(
                "entry_id",
                "entry_date",
                "reference",
                "description",
                "line_no",
                "account_code",
                "side",
                "amount",
                "currency",
                "functional_amount",
                "functional_currency",
                "fx_rate",
                "memo",
                "reversal_of",
            )
            // note: pages keep memory flat for large exports; each page is its own read transaction
            var offset = 0L
            do {
                val page = postings.find(EntryQuery(from, to, filter, EXPORT_PAGE, offset))
                for (entry in page.entries) {
                    entry.lines.forEachIndexed { index, line ->
                        out.row(
                            entry.id,
                            entry.entryDate,
                            entry.reference,
                            entry.description,
                            index + 1,
                            codes[line.accountId],
                            line.side.name,
                            line.amount.amount,
                            line.amount.currency.currencyCode,
                            line.functionalAmount.amount,
                            line.functionalAmount.currency.currencyCode,
                            line.fxRate,
                            line.memo,
                            entry.reversalOf,
                        )
                    }
                }
                offset += page.entries.size
            } while (page.entries.isNotEmpty() && offset < page.total)
        }
    }

    @GetMapping("/accounts/{id}/statement.csv", produces = [CSV])
    @Operation(summary = "Account statement as CSV")
    fun statementCsv(
        @PathVariable id: UUID,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<StreamingResponseBody> {
        val statement = balances.statement(AccountId(id), from, to)
        return csv("statement-${statement.account.code}-$from-$to.csv") { out ->
            out.row("entry_date", "entry_id", "description", "side", "amount", "running_balance", "memo")
            out.row(from, null, "Opening balance", null, null, statement.opening.amount, null)
            for (line in statement.lines) {
                out.row(
                    line.entryDate,
                    line.entryId,
                    line.description,
                    line.side.name,
                    line.amount.amount,
                    line.runningBalance.amount,
                    line.memo,
                )
            }
        }
    }

    private fun csv(
        filename: String,
        body: (CsvWriter) -> Unit,
    ): ResponseEntity<StreamingResponseBody> {
        val stream =
            StreamingResponseBody { output ->
                val writer = CsvWriter(OutputStreamWriter(output, Charsets.UTF_8))
                body(writer)
                writer.flush()
            }
        return ResponseEntity
            .ok()
            .contentType(MediaType.parseMediaType("$CSV;charset=UTF-8"))
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition
                    .attachment()
                    .filename(filename)
                    .build()
                    .toString(),
            ).body(stream)
    }

    companion object {
        const val CSV = "text/csv"
        private const val EXPORT_PAGE = 500
    }
}
