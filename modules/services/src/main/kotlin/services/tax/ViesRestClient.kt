package services.tax

import domain.client.VatVerificationStatus
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class ViesRestClient(
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
    private val endpoint: URI = URI.create("https://ec.europa.eu/taxation_customs/vies/rest-api/check-vat-number")
) {
    internal fun lookup(prefix: String, number: String): VatVerificationStatus {
        val body = buildJsonObject {
            put("countryCode", prefix)
            put("vatNumber", number)
        }.toString()
        val request = HttpRequest.newBuilder(endpoint)
            .timeout(Duration.ofSeconds(5))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        return try {
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) return VatVerificationStatus.UNAVAILABLE
            val result = Json.parseToJsonElement(response.body()) as? JsonObject
                ?: return VatVerificationStatus.UNAVAILABLE
            val errors = result["errorWrappers"]
            if (errors != null && errors != JsonNull && errors != JsonArray(emptyList())) {
                return VatVerificationStatus.UNAVAILABLE
            }
            when ((result["valid"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull) {
                true -> VatVerificationStatus.VALID
                false -> VatVerificationStatus.INVALID
                null -> VatVerificationStatus.UNAVAILABLE
            }
        } catch (_: IOException) {
            VatVerificationStatus.UNAVAILABLE
        } catch (_: SerializationException) {
            VatVerificationStatus.UNAVAILABLE
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            VatVerificationStatus.UNAVAILABLE
        }
    }
}
