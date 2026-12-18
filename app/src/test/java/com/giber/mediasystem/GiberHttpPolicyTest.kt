package com.giber.mediasystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class GiberHttpPolicyTest {
    private val fixtureToken = "a".repeat(32)
    private val validHost = "giber.local:8443"

    private fun parse(method: String = "GET", path: String = "/$fixtureToken", vararg headers: String): GiberHttpPolicy.Request {
        val request = "$method $path HTTP/1.1\r\n" + headers.joinToString("\r\n") + "\r\n\r\n"
        return GiberHttpPolicy.parse(request.byteInputStream(Charsets.US_ASCII))
    }

    private fun rejects(status: String, block: () -> Unit) {
        try {
            block()
            fail("Expected $status")
        } catch (e: GiberHttpPolicy.Rejected) {
            assertEquals(status, e.status)
        }
    }

    @Test fun acceptsValidRequestAndNormalizesHeaderNames() {
        val request = parse("GET", "/$fixtureToken/state", "HOST: $validHost", "X-Giber-Control: 1")
        assertEquals("GET", request.method)
        assertEquals(validHost, request.headers["host"])
        assertEquals("state", GiberHttpPolicy.command(request.path, fixtureToken))
        GiberHttpPolicy.authority(request, "192.0.2.1", 8443)
    }

    @Test fun rejectsMissingOrDuplicateHost() {
        rejects("400 Bad Request") { parse("GET", "/$fixtureToken", "Origin: https://$validHost") }
        rejects("400 Bad Request") { parse("GET", "/$fixtureToken", "Host: $validHost", "host: $validHost") }
    }

    @Test fun rejectsRequestBodiesAndTransferEncoding() {
        rejects("400 Bad Request") { parse("POST", "/$fixtureToken/state", "Host: $validHost", "Content-Length: 1") }
        rejects("400 Bad Request") { parse("POST", "/$fixtureToken/state", "Host: $validHost", "Transfer-Encoding: chunked") }
    }

    @Test fun rejectsUnsupportedMethodAndEncodedRoute() {
        rejects("405 Method Not Allowed") { parse("PUT", "/$fixtureToken/state", "Host: $validHost") }
        rejects("400 Bad Request") { parse("GET", "/$fixtureToken/%73tate", "Host: $validHost") }
    }

    @Test fun rejectsUnexpectedAuthorityAndOrigin() {
        rejects("403 Forbidden") {
            GiberHttpPolicy.authority(parse("GET", "/$fixtureToken", "Host: example.invalid:8443"), "192.0.2.1", 8443)
        }
        rejects("403 Forbidden") {
            GiberHttpPolicy.authority(parse("GET", "/$fixtureToken/state", "Host: $validHost", "Origin: https://example.invalid"), "192.0.2.1", 8443)
        }
    }

    @Test fun rejectsCrossSiteSubresourceRequest() {
        rejects("403 Forbidden") {
            val request = parse("GET", "/$fixtureToken/state", "Host: $validHost", "Sec-Fetch-Site: cross-site")
            GiberHttpPolicy.authority(request, "192.0.2.1", 8443)
        }
    }

    @Test fun acceptsOnlyTheExpectedToken() {
        assertEquals("", GiberHttpPolicy.command("/$fixtureToken", fixtureToken))
        assertEquals("state", GiberHttpPolicy.command("/$fixtureToken/state", fixtureToken))
        assertNull(GiberHttpPolicy.command("/${"b".repeat(32)}/state", fixtureToken))
        assertNull(GiberHttpPolicy.command("/short/state", fixtureToken))
    }
}
