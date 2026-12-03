package dev.ktledger.api.web

import dev.ktledger.api.dto.PeriodResponse
import dev.ktledger.domain.period.AccountingPeriod
import dev.ktledger.persistence.service.PeriodService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/periods")
@Tag(name = "Periods")
class PeriodController(
    private val periods: PeriodService,
) {
    @GetMapping
    fun list(): List<PeriodResponse> = periods.list().map(PeriodResponse::of)

    @GetMapping("/{period}")
    fun get(
        @PathVariable period: String,
    ): ResponseEntity<PeriodResponse> = respond(periods.get(AccountingPeriod.parse(period)))

    @PostMapping("/{period}/close")
    @Operation(summary = "Close a month: posts the closing entry and blocks further postings")
    fun close(
        @PathVariable period: String,
        @RequestHeader(HttpHeaders.IF_MATCH, required = false) ifMatch: String?,
    ): ResponseEntity<PeriodResponse> = respond(periods.close(AccountingPeriod.parse(period), Versioning.parseIfMatch(ifMatch)))

    @PostMapping("/{period}/reopen")
    @Operation(summary = "Reopen the most recently closed month and reverse its closing entry")
    fun reopen(
        @PathVariable period: String,
        @RequestHeader(HttpHeaders.IF_MATCH, required = false) ifMatch: String?,
    ): ResponseEntity<PeriodResponse> = respond(periods.reopen(AccountingPeriod.parse(period), Versioning.parseIfMatch(ifMatch)))

    private fun respond(period: AccountingPeriod) =
        ResponseEntity
            .ok()
            .eTag(
                Versioning.etag(period.version),
            ).body(PeriodResponse.of(period))
}
