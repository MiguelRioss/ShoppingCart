@file:kotlinx.serialization.UseSerializers(OrderAmountSerializer::class)

package domain.order

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable

enum class OrderStatus { PENDING_PAYMENT, PAID, PAYMENT_FAILED, EXPIRED }

data class Order(
    val id: String,
    val checkoutSessionId: String,
    val userId: UUID?,
    val snapshot: OrderSnapshot,
    val status: OrderStatus = OrderStatus.PENDING_PAYMENT,
    val createdAt: Instant = Instant.now(),
    val paymentId: String? = null,
    val amountPaidMinor: Long? = null,
    val paidCurrency: String? = null,
    val paidAt: Instant? = null,
    val invoiceNumber: String? = null
)

/** Checkout-time values, independent of later edits to the account or catalogue. */
@Serializable
data class OrderSnapshot(
    val cartId: String? = null,
    val cartUpdatedAt: String? = null,
    val userId: String? = null,
    val customerEmail: String? = null,
    val customerFirstName: String? = null,
    val customerLastName: String? = null,
    val customerPhone: String? = null,
    val billingCustomer: OrderBillingCustomer? = null,
    val vatVerification: OrderVatVerification? = null,
    val currency: String? = null,
    val productSubtotal: BigDecimal? = null,
    val shippingTotal: BigDecimal? = null,
    val total: BigDecimal? = null,
    val items: List<OrderItem> = emptyList(),
    val shipping: OrderShipping? = null,
    val deliveryAddress: OrderAddress? = null,
    val cartProducts: List<OrderCartProduct> = emptyList(),
    val taxAmount: BigDecimal? = null,
    val taxCurrency: String? = null,
    val taxCalculation: String? = null,
    val invoiceIssuerAccount: String? = null
)

@Serializable
data class OrderItem(
    val productId: Long,
    val name: String,
    val quantity: Int,
    val amountTotal: BigDecimal,
    val currency: String,
    val description: String? = null,
    val imageUrl: String? = null,
    val generalLeadTime: String? = null
)

@Serializable
data class OrderCartProduct(
    val productId: Long,
    val isSample: Boolean,
    val totalPricePerProduct: BigDecimal,
    val squareMeters: Double? = null,
    val amountBoxes: Int? = null,
    val sampleUnits: Int? = null
)

@Serializable
data class OrderAddress(
    val company: String? = null,
    val addressLine1: String? = null,
    val addressLine2: String? = null,
    val townOrCity: String? = null,
    val postcode: String? = null,
    val country: String? = null
)

@Serializable
data class OrderBillingCustomer(
    val company: String? = null,
    val vatNumber: String? = null,
    val address: OrderAddress? = null
)

@Serializable
data class OrderVatVerification(val number: String, val status: String, val checkedAt: String)

@Serializable
data class OrderShipping(
    val amountTotal: BigDecimal,
    val currency: String,
    val serviceType: String? = null,
    val serviceName: String? = null,
    val estimatedDeliveryDate: String? = null,
    val originalAmount: BigDecimal? = null,
    val originalCurrency: String? = null,
    val originServiceTypes: List<String> = emptyList()
)

@Serializable
data class ShipmentBookingDetails(
    val provider: String? = null,
    val shipmentId: String? = null,
    val masterTrackingNumber: String? = null,
    val serviceType: String? = null,
    val shipDate: String? = null,
    val requestedShippingDate: String? = null,
    val packages: List<ShipmentBookingPackage> = emptyList(),
    val documents: List<ShipmentBookingDocument> = emptyList(),
    val alerts: List<String> = emptyList()
)

@Serializable
data class ShipmentBookingPackage(val sequenceNumber: Int? = null, val trackingNumber: String? = null)

@Serializable
data class ShipmentBookingDocument(
    val type: String,
    val format: String? = null,
    val url: String? = null,
    val contentBase64: String? = null
)
