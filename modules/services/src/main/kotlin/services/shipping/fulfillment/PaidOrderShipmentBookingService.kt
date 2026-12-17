package services.shipping.fulfillment

import config.Environment
import db.OrderRepository
import domain.order.ShipmentBookingDetails
import domain.order.ShipmentBookingPackage
import domain.order.ShipmentBookingDocument
import domain.order.OrderFulfillment
import domain.shipment.ShipmentAddress
import domain.shipment.ShipmentContact
import domain.shipment.ShipmentRequest
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Base64
import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.serialization.json.Json
import shipment.core.ShippingProvider
import services.shipping.AccountRoutingShippingProvider
import services.shipping.ProductShipmentRequestMapper

/** Books FedEx shipments for paid orders in sandbox or production with durable duplicate protection. */
class PaidOrderShipmentBookingService(
    private val orders: OrderRepository,
    private val requestMapper: ProductShipmentRequestMapper,
    private val carrier: ShippingProvider,
    private val mode: () -> String? = { Environment.get("FEDEX_MODE") }
) {
    private val logger = Logger.getLogger(javaClass.name)

    fun bookPaidOrder(orderId: String, shippingDate: LocalDate): Boolean {
        check(mode()?.trim()?.uppercase() in setOf("SANDBOX", "PRODUCTION")) {
            "FedEx shipment booking requires FEDEX_MODE=SANDBOX or PRODUCTION"
        }
        val order = orders.findFulfillment(orderId)
            ?: throw IllegalArgumentException("Order not found: $orderId")
        return bookPaidCheckout(order, shippingDate)
    }

    /** Legacy checkout entry point retained for existing callers and tests. */
    fun bookPaidOrder(checkoutId: String): Boolean {
        if (mode()?.trim()?.uppercase() !in setOf("SANDBOX", "PRODUCTION")) return false
        val order = orders.findFulfillmentByCheckout(checkoutId)
            ?: throw IllegalArgumentException("Order not found for checkout $checkoutId")
        return bookPaidCheckout(order, LocalDate.now())
    }

    private fun bookPaidCheckout(order: OrderFulfillment, shippingDate: LocalDate): Boolean {
        val checkoutId = order.checkoutId
        val destination = order.deliveryAddress
        val to = destination.toShipmentAddress()
        val customerName = order.contact.fullName ?: destination.company ?: "Customer"
        val phone = order.contact.phone
            ?: throw IllegalArgumentException("Customer phone is required for FedEx shipment booking")
        val shipmentRequests = try {
            requestMapper.toShipmentShippingRequests(order.cart)
        } catch (error: Exception) {
            recordPreflightFailure(checkoutId, error)
            return false
        }
        val serviceTypes = order.originServiceTypes
        if (serviceTypes.size != shipmentRequests.size) {
            recordPreflightFailure(checkoutId,
                IllegalArgumentException("Checkout snapshot is missing the selected FedEx service for each origin"))
            return false
        }
        shipmentRequests.forEachIndexed { index, request ->
            val originKey = "origin-${index + 1}"
            if (!orders.claimShipmentBooking(checkoutId, originKey)) {
                val prior = orders.findShipmentBookings(checkoutId).firstOrNull { it.originKey == originKey }
                check(prior?.status == "BOOKED" && prior.requestedShippingDate == shippingDate) {
                    "Shipment booking $originKey already exists with a different date or requires manual review"
                }
                return@forEachIndexed
            }
            val shipmentRequest = try {
                
                    ShipmentRequest(
                        from = request.from,
                        shipperContact = request.shipperContact
                            ?: throw IllegalArgumentException("Supplier phone/contact is required for FedEx shipment booking"),
                        to = to,
                        recipientContact = ShipmentContact(
                            personName = customerName,
                            phoneNumber = phone,
                            companyName = destination.company
                        ),
                        packages = request.products,
                        serviceType = serviceTypes[index]
                    )
            } catch (error: Exception) {
                val diagnostic = "  request preparation error: ${error.javaClass.simpleName}: ${error.message ?: "invalid shipment request"}"
                orders.failShipmentBooking(checkoutId, originKey, diagnostic)
                logger.log(Level.SEVERE, "FedEx shipment request preparation failed:\n  checkoutId: $checkoutId\n  originKey: $originKey\n$diagnostic", error)
                return@forEachIndexed
            }
            try {
                val shipment = (carrier as? AccountRoutingShippingProvider)?.prepareShipping(shipmentRequest, shippingDate)
                    ?: carrier.prepareShipping(shipmentRequest)
                val booking = ShipmentBookingDetails(
                    provider = shipment.provider.name,
                    shipmentId = shipment.shipmentId,
                    masterTrackingNumber = shipment.masterTrackingNumber,
                    serviceType = shipment.serviceType,
                    shipDate = shipment.shipDate,
                    requestedShippingDate = shippingDate.toString(),
                    packages = shipment.packages.map { ShipmentBookingPackage(it.sequenceNumber, it.trackingNumber) },
                    documents = shipment.documents.map {
                        ShipmentBookingDocument(
                            it.type.name, it.format, it.url,
                            it.content?.takeIf { bytes -> bytes.isNotEmpty() }
                                ?.let { bytes -> Base64.getEncoder().encodeToString(bytes) }
                        )
                    },
                    alerts = shipment.alerts.map { it.toString() }
                )
                orders.completeShipmentBooking(checkoutId, originKey, booking)
            } catch (error: Exception) {
                // A timeout can happen after FedEx creates the shipment. Never auto-book a second label.
                val diagnostic = error.toBookingDiagnostic(shipmentRequest)
                orders.failShipmentBooking(checkoutId, originKey, diagnostic)
                logger.log(Level.SEVERE, "FedEx shipment booking needs review:\n" +
                    "  checkoutId: $checkoutId\n" +
                    "  originKey: $originKey\n" +
                    diagnostic, error)
            }
        }
        val bookings = orders.findShipmentBookings(checkoutId)
        return bookings.size == shipmentRequests.size && bookings.all { booking ->
            booking.status == "BOOKED" && booking.masterTrackingNumber != null
        }
    }

    private fun recordPreflightFailure(checkoutId: String, error: Exception) {
        if (orders.claimShipmentBooking(checkoutId, "preflight")) {
            orders.failShipmentBooking(checkoutId, "preflight",
                "${error.javaClass.simpleName}: ${error.message ?: "Shipment data requires review"}")
        }
        logger.log(Level.SEVERE, "FedEx shipment preflight needs review checkoutId=$checkoutId", error)
    }

    private fun Exception.toBookingDiagnostic(request: ShipmentRequest): String = when (this) {
        is error.FedExServiceException -> buildString {
            appendLine("    originCountry: ${request.from.countryCode}")
            appendLine("    destinationCountry: ${request.to.countryCode}")
            appendLine("  response:")
            appendLine("    status: ${statusCode ?: "unknown"}")
            appendLine("    sdkCode: ${errorCode.name} (${errorCode.code})")
            appendLine("    message: ${message ?: "FedEx rejected the shipment"}")
            append("    details:\n")
            append(description.toIndentedJson("      ") ?: "      (no response body)")
        }
        else -> "  error: ${javaClass.simpleName}: ${message ?: "FedEx booking outcome requires review"}"
    }

    private fun String?.toIndentedJson(indent: String): String? {
        if (this.isNullOrBlank()) return null
        val formatted = runCatching {
            @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
            Json { prettyPrint = true; prettyPrintIndent = "  " }
                .parseToJsonElement(this).toString()
        }.getOrDefault(this)
        return formatted.lineSequence().joinToString("\n") { "$indent$it" }
    }

}
