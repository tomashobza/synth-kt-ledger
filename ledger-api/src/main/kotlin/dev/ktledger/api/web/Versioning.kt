package dev.ktledger.api.web

import dev.ktledger.domain.ValidationException

/** Optimistic-locking versions are exposed as strong ETags: `"<version>"`. */
object Versioning {
    fun etag(version: Long): String = "\"$version\""

    /** Parses an `If-Match` header; null means the client opted out of the precondition. */
    fun parseIfMatch(header: String?): Long? {
        if (header == null || header.trim() == "*") return null
        val trimmed = header.trim().removePrefix("W/")
        return trimmed.removeSurrounding("\"").toLongOrNull()
            ?: throw ValidationException("If-Match must be an ETag returned by this API, got '$header'")
    }
}
