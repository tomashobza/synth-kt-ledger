package dev.ktledger.api.web

import dev.ktledger.api.dto.EntryResponse
import dev.ktledger.api.dto.PageResponse
import dev.ktledger.api.dto.PostEntryRequest
import dev.ktledger.api.dto.ReverseEntryRequest
import dev.ktledger.domain.AccountId
import dev.ktledger.domain.EntryId
import dev.ktledger.domain.journal.JournalEntryDraft
import dev.ktledger.domain.journal.LineDraft
import dev.ktledger.domain.money.Money
import dev.ktledger.persistence.repository.EntryQuery
import dev.ktledger.persistence.service.PostingResult
import dev.ktledger.persistence.service.PostingService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.support.ServletUriComponentsBuilder
import java.time.LocalDate
import java.util.UUID

@RestController
@RequestMapping("/api/v1/journal-entries")
@Tag(name = "Journal entries")
class JournalEntryController(
    private val postings: PostingService,
) {
    @PostMapping
    @Operation(summary = "Post a balanced journal entry. Retrying with the same Idempotency-Key returns the original entry.")
    fun post(
        @Valid @RequestBody request: PostEntryRequest,
        @Parameter(description = "Client-chosen key that makes retries safe")
        @RequestHeader(IDEMPOTENCY_KEY, required = false) idempotencyKey: String?,
    ): ResponseEntity<EntryResponse> {
        val draft =
            JournalEntryDraft(
                entryDate = request.entryDate,
                description = request.description,
                reference = request.reference,
                lines =
                    request.lines.map {
                        LineDraft(AccountId(it.accountId), it.side, it.amount, it.currency?.let(Money::currency), it.memo)
                    },
            )
        return respond(postings.post(draft, idempotencyKey))
    }

    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): EntryResponse = EntryResponse.of(postings.get(EntryId(id)))

    @GetMapping
    @Operation(summary = "List entries in date order, optionally for one account")
    fun list(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @RequestParam(required = false) accountId: UUID?,
        @RequestParam(defaultValue = "50") limit: Int,
        @RequestParam(defaultValue = "0") offset: Long,
    ): PageResponse<EntryResponse> {
        val page = postings.find(EntryQuery(from, to, accountId?.let(::AccountId), limit, offset))
        return PageResponse(page.entries.map(EntryResponse::of), page.total, limit, offset)
    }

    @PostMapping("/{id}/reverse")
    @Operation(summary = "Post the mirror entry that cancels an entry")
    fun reverse(
        @PathVariable id: UUID,
        @Valid @RequestBody(required = false) request: ReverseEntryRequest?,
        @RequestHeader(IDEMPOTENCY_KEY, required = false) idempotencyKey: String?,
    ): ResponseEntity<EntryResponse> = respond(postings.reverse(EntryId(id), request?.entryDate, request?.description, idempotencyKey))

    private fun respond(result: PostingResult): ResponseEntity<EntryResponse> {
        val body = EntryResponse.of(result.entry)
        if (result.replayed) return ResponseEntity.ok().header(REPLAYED_HEADER, "true").body(body)
        val location =
            ServletUriComponentsBuilder
                .fromCurrentContextPath()
                .path("/api/v1/journal-entries/{id}")
                .buildAndExpand(result.entry.id.value)
                .toUri()
        return ResponseEntity.status(HttpStatus.CREATED).location(location).body(body)
    }

    companion object {
        const val IDEMPOTENCY_KEY = "Idempotency-Key"
        const val REPLAYED_HEADER = "Idempotent-Replayed"
    }
}
