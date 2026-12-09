package services.tax

import domain.client.VatVerification
import domain.client.VatVerificationStatus
import java.time.Clock
import java.util.Locale

fun interface VatVerifier {
    fun verify(number: String): VatVerification
}

class ViesVatVerifier(
    private val clock: Clock = Clock.systemUTC(),
    private val restClient: ViesRestClient = ViesRestClient()
) : VatVerifier {
    override fun verify(number: String): VatVerification {
        val normalized = number.uppercase(Locale.ROOT).filterNot { it.isWhitespace() || it == '-' || it == '.' }
        val prefix = normalized.take(2)
        val nationalNumber = normalized.drop(2)
        val status = when {
            prefix !in VIES_PREFIXES && prefix.matches(Regex("[A-Z]{2}")) -> VatVerificationStatus.UNSUPPORTED
            prefix !in VIES_PREFIXES || !nationalNumber.matches(Regex("[A-Z0-9]{2,12}")) ->
                VatVerificationStatus.INVALID
            else -> restClient.lookup(prefix, nationalNumber)
        }
        return VatVerification(normalized, status, clock.instant())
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
