package services.tax

import com.sun.net.httpserver.HttpServer
import domain.client.VatVerificationStatus
import java.net.InetSocketAddress
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals

class ViesVatVerifierTest {
    @Test
    fun `live VIES confirms Siemens AG German VAT number`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getenv("RUN_LIVE_VIES_TEST") == "true")
        val verification = ViesVatVerifier().verify("DE129274202")
        assertEquals("DE129274202", verification.number)
        assertEquals(VatVerificationStatus.VALID, verification.status)
    }


    @Test
    fun `normalizes VAT number and distinguishes an outage from an invalid number`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var restRequestBody = ""
        var restResponse = """{"valid":true}"""
        server.createContext("/rest") { exchange ->
            restRequestBody = exchange.requestBody.bufferedReader().use { it.readText() }
            val response = restResponse.toByteArray()
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val verifier = ViesVatVerifier(restClient = ViesRestClient(endpoint = URI.create("$baseUrl/rest")))
            val verification = verifier.verify(" fr 123-456-789 ")
            assertEquals("FR123456789", verification.number)
            assertEquals(VatVerificationStatus.VALID, verification.status)
            assertEquals("""{"countryCode":"FR","vatNumber":"123456789"}""", restRequestBody)
            restResponse = """{"valid":false}"""
            assertEquals(VatVerificationStatus.INVALID, verifier.verify("FR123456789").status)
            restResponse = """{"valid":false,"errorWrappers":[{"error":"MS_MAX_CONCURRENT_REQ"}]}"""
            assertEquals(VatVerificationStatus.UNAVAILABLE, verifier.verify("FR123456789").status)
        } finally {
            server.stop(0)
        }
    }
}
