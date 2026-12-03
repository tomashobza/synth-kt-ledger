package dev.ktledger.api.error

import dev.ktledger.domain.LedgerException
import dev.ktledger.domain.ValidationException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import java.net.URI

/** Maps every error to RFC 9457 problem+json with a stable `type` derived from the domain error code. */
@RestControllerAdvice
class ProblemDetailsAdvice : ResponseEntityExceptionHandler() {
    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(LedgerException::class)
    fun handleLedger(e: LedgerException): ProblemDetail {
        val status = statusFor(e.code)
        return problem(status, e.code, e.message ?: e.code).apply {
            if (e is ValidationException) setProperty("violations", e.violations)
        }
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun handleTypeMismatch(e: MethodArgumentTypeMismatchException): ProblemDetail =
        problem(HttpStatus.BAD_REQUEST, "invalid-parameter", "Parameter '${e.name}' has an invalid value '${e.value}'")

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(e: IllegalArgumentException): ProblemDetail =
        problem(HttpStatus.BAD_REQUEST, "invalid-parameter", e.message ?: "Invalid request")

    override fun handleMethodArgumentNotValid(
        ex: MethodArgumentNotValidException,
        headers: HttpHeaders,
        status: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any> {
        val violations =
            ex.bindingResult.fieldErrors
                .map { "${it.field} ${it.defaultMessage}" }
                .sorted()
        val body =
            problem(
                HttpStatus.BAD_REQUEST,
                "validation-failed",
                "Request validation failed",
            ).apply { setProperty("violations", violations) }
        return ResponseEntity.badRequest().body(body)
    }

    override fun handleHandlerMethodValidationException(
        ex: HandlerMethodValidationException,
        headers: HttpHeaders,
        status: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any> {
        val violations = ex.allErrors.map { it.defaultMessage ?: it.toString() }.sorted()
        val body =
            problem(
                HttpStatus.BAD_REQUEST,
                "validation-failed",
                "Request validation failed",
            ).apply { setProperty("violations", violations) }
        return ResponseEntity.badRequest().body(body)
    }

    override fun handleHttpMessageNotReadable(
        ex: HttpMessageNotReadableException,
        headers: HttpHeaders,
        status: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any> {
        // note: Jackson's message names the offending field without echoing the payload back
        val detail =
            ex.mostSpecificCause.message
                ?.lineSequence()
                ?.firstOrNull()
                ?.take(MAX_DETAIL) ?: "Malformed request body"
        return ResponseEntity.badRequest().body(problem(HttpStatus.BAD_REQUEST, "malformed-request", detail))
    }

    @ExceptionHandler(Exception::class)
    fun handleUnexpected(e: Exception): ProblemDetail {
        log.error("Unhandled error", e)
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "internal-error", "An unexpected error occurred")
    }

    companion object {
        private const val MAX_DETAIL = 300
        const val TYPE_PREFIX = "https://kt-ledger.dev/problems/"

        fun statusFor(code: String): HttpStatus =
            when (code) {
                "validation-failed", "invalid-parameter" -> HttpStatus.BAD_REQUEST
                "account-not-found", "entry-not-found" -> HttpStatus.NOT_FOUND
                "version-conflict", "account-code-taken", "entry-already-reversed" -> HttpStatus.CONFLICT
                "precondition-required" -> HttpStatus.PRECONDITION_REQUIRED
                else -> HttpStatus.UNPROCESSABLE_ENTITY
            }

        fun problem(
            status: HttpStatus,
            code: String,
            detail: String,
        ): ProblemDetail =
            ProblemDetail.forStatusAndDetail(status, detail).apply {
                type = URI.create(TYPE_PREFIX + code)
                title = code.replace('-', ' ').replaceFirstChar(Char::uppercase)
                setProperty("code", code)
            }
    }
}
