package dev.ktledger.api.web

import dev.ktledger.api.dto.FxQuoteResponse
import dev.ktledger.api.dto.FxRateResponse
import dev.ktledger.api.dto.FxRatesRequest
import dev.ktledger.domain.fx.FxRate
import dev.ktledger.domain.money.Money
import dev.ktledger.persistence.service.FxRateService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.LocalDate

@RestController
@RequestMapping("/api/v1/fx-rates")
@Tag(name = "FX rates")
class FxRateController(
    private val rates: FxRateService,
    private val clock: Clock,
) {
    @PutMapping
    @Operation(summary = "Insert or replace rates, keyed by pair and effective date")
    fun upsert(
        @Valid @RequestBody request: FxRatesRequest,
    ): List<FxRateResponse> =
        rates
            .upsert(request.rates.map { FxRate(Money.currency(it.base), Money.currency(it.quote), it.rate, it.effectiveDate) })
            .map(FxRateResponse::of)

    @GetMapping
    fun list(
        @RequestParam(required = false) base: String?,
        @RequestParam(required = false) quote: String?,
    ): List<FxRateResponse> = rates.list(base?.let(Money::currency), quote?.let(Money::currency)).map(FxRateResponse::of)

    @GetMapping("/quote")
    @Operation(summary = "Rate that would be used to convert between two currencies on a date")
    fun quote(
        @RequestParam from: String,
        @RequestParam to: String,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) on: LocalDate?,
    ): FxQuoteResponse = FxQuoteResponse.of(rates.quote(Money.currency(from), Money.currency(to), on ?: LocalDate.now(clock)))
}
