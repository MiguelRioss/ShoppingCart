package domain.client

import java.time.Instant

enum class VatVerificationStatus {
    VALID, INVALID, UNAVAILABLE, UNSUPPORTED
}

data class VatVerification(
    val number: String,
    val status: VatVerificationStatus,
    val checkedAt: Instant
)
