package services.tax

import com.sun.net.httpserver.HttpServer
import domain.client.VatVerificationStatus
import java.net.InetSocketAddress
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ViesVatVerifierTest {
    @Test
    fun `normalizes VAT number and distinguishes an outage from an invalid number`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var statusCode = 200
        var valid = true
        var requestBody = ""
        server.createContext("/") { exchange ->
            requestBody = exchange.requestBody.bufferedReader().use { it.readText() }
            val response = """
                <checkVatResponse xmlns="urn:ec.europa.eu:taxud:vies:services:checkVat:types">
                    <valid>$valid</valid>
                </checkVatResponse>
            """.trimIndent().toByteArray()
            exchange.sendResponseHeaders(statusCode, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val verifier = ViesVatVerifier(endpoint = URI.create("http://127.0.0.1:${server.address.port}/"))
            val verification = verifier.verify(" fr 123-456-789 ")
            assertEquals("FR123456789", verification.number)
            assertEquals(VatVerificationStatus.VALID, verification.status)
            assertTrue(requestBody.contains("<v:vatNumber>123456789</v:vatNumber>"))
            valid = false
            assertEquals(VatVerificationStatus.INVALID, verifier.verify("FR123456789").status)
            statusCode = 503
            assertEquals(VatVerificationStatus.UNAVAILABLE, verifier.verify("FR123456789").status)
        } finally {
            server.stop(0)
        }
    }
}
