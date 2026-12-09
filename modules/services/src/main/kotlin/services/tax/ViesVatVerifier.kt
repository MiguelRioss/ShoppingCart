package services.tax

import domain.client.VatVerification
import domain.client.VatVerificationStatus
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Duration
import java.util.Locale
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException

fun interface VatVerifier {
    fun verify(number: String): VatVerification
}

class ViesVatVerifier(
    private val clock: Clock = Clock.systemUTC(),
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
    private val endpoint: URI = URI.create("https://ec.europa.eu/taxation_customs/vies/services/checkVatService")
) : VatVerifier {
    override fun verify(number: String): VatVerification {
        val normalized = number.uppercase(Locale.ROOT).filterNot { it.isWhitespace() || it == '-' || it == '.' }
        val prefix = normalized.take(2)
        val nationalNumber = normalized.drop(2)
        val status = when {
            prefix !in VIES_PREFIXES && prefix.matches(Regex("[A-Z]{2}")) -> VatVerificationStatus.UNSUPPORTED
            prefix !in VIES_PREFIXES || !nationalNumber.matches(Regex("[A-Z0-9]{2,12}")) ->
                VatVerificationStatus.INVALID
            else -> lookup(prefix, nationalNumber)
        }
        return VatVerification(normalized, status, clock.instant())
    }

    private fun lookup(prefix: String, number: String): VatVerificationStatus {
        val body = """
            <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/" xmlns:v="urn:ec.europa.eu:taxud:vies:services:checkVat:types">
              <soap:Body><v:checkVat><v:countryCode>$prefix</v:countryCode><v:vatNumber>$number</v:vatNumber></v:checkVat></soap:Body>
            </soap:Envelope>
        """.trimIndent()
        val request = HttpRequest.newBuilder(endpoint)
            .timeout(Duration.ofSeconds(5))
            .header("Content-Type", "text/xml; charset=UTF-8")
            .header("SOAPAction", "\"\"")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        return try {
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() == 200) parseStatus(response.body()) else VatVerificationStatus.UNAVAILABLE
        } catch (_: IOException) {
            VatVerificationStatus.UNAVAILABLE
        } catch (_: XMLStreamException) {
            VatVerificationStatus.UNAVAILABLE
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            VatVerificationStatus.UNAVAILABLE
        }
    }

    private fun parseStatus(body: String): VatVerificationStatus {
        val factory = XMLInputFactory.newFactory().apply {
            setProperty(XMLInputFactory.SUPPORT_DTD, false)
            setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        }
        val reader = factory.createXMLStreamReader(StringReader(body))
        try {
            while (reader.hasNext()) {
                if (reader.next() == XMLStreamConstants.START_ELEMENT &&
                    reader.localName == "valid" && reader.namespaceURI == "urn:ec.europa.eu:taxud:vies:services:checkVat:types"
                ) {
                    return when (reader.elementText.trim()) {
                        "true", "1" -> VatVerificationStatus.VALID
                        "false", "0" -> VatVerificationStatus.INVALID
                        else -> VatVerificationStatus.UNAVAILABLE
                    }
                }
            }
        } finally {
            reader.close()
        }
        return VatVerificationStatus.UNAVAILABLE
    }

    companion object {
        private val VIES_PREFIXES = setOf(
            "AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR", "DE", "EL", "HU",
            "IE", "IT", "LV", "LT", "LU", "MT", "NL", "PL", "PT", "RO", "SK", "SI", "ES", "SE", "XI"
        )

        fun isOtherEuDestination(country: String?): Boolean =
            country == "GR" || (country != null && country !in setOf("PT", "XI", "EL") && country in VIES_PREFIXES)
    }
}
