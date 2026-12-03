package dev.ktledger.api.web

import dev.ktledger.domain.ValidationException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class VersioningTest {
    @Test
    fun `round trips versions through ETags`() {
        Versioning.etag(7) shouldBe "\"7\""
        Versioning.parseIfMatch(Versioning.etag(7)) shouldBe 7
        Versioning.parseIfMatch("W/\"3\"") shouldBe 3
        Versioning.parseIfMatch(" \"12\" ") shouldBe 12
    }

    @Test
    fun `absent or wildcard If-Match skips the precondition`() {
        Versioning.parseIfMatch(null).shouldBeNull()
        Versioning.parseIfMatch("*").shouldBeNull()
    }

    @Test
    fun `rejects foreign ETags`() {
        shouldThrow<ValidationException> { Versioning.parseIfMatch("\"abc\"") }
    }
}
