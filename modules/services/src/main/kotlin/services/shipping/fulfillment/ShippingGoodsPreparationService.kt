package services.shipping.fulfillment

import db.OrderRepository
import java.time.LocalDate
import kotlinx.serialization.json.*
import services.orderemail.ShippingGoodsEmailSender

/** Books a dated FedEx shipment, then creates and emails its two fulfilment PDFs. */
class ShippingGoodsPreparationService(
    private val orders: OrderRepository,
    private val booking: PaidOrderShipmentBookingService,
    private val emailSender: ShippingGoodsEmailSender
) {
    fun prepare(orderId: String, shippingDate: LocalDate): JsonObject {
        check(booking.bookPaidOrder(orderId, shippingDate)) {
            "FedEx did not confirm every shipment AWB; fulfilment emails were not sent"
        }
        val order = orders.findFulfillment(orderId)
            ?: throw IllegalArgumentException("Order not found: $orderId")
        val awbs = orders.findShipmentBookings(order.checkoutId)
            .filter { it.status == "BOOKED" && it.requestedShippingDate == shippingDate }
            .mapNotNull { it.masterTrackingNumber }.distinct()
        check(awbs.isNotEmpty()) { "FedEx booking did not return an AWB" }
        val responses = emailSender.sendBoth(orderId, shippingDate)
        return buildJsonObject {
            put("orderId", orderId)
            put("shippingDate", shippingDate.toString())
            put("awb", awbs.joinToString(", "))
            put("emails", JsonArray(responses.map { response ->
                buildJsonObject {
                    response["templateId"]?.let { put("templateId", it) }
                    response["emailId"]?.let { put("emailId", it) }
                    response["messageId"]?.let { put("messageId", it) }
                    put("status", response["status"] ?: JsonPrimitive("accepted"))
                }
            }))
        }
    }

}
