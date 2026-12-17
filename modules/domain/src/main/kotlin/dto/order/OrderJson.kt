package dto.order

import domain.order.Order
import domain.order.OrderShipmentBooking
import domain.order.OrderSnapshot
import kotlinx.serialization.json.*

fun OrderSnapshot.toJson(): JsonObject = Json.encodeToJsonElement(OrderSnapshot.serializer(), this).jsonObject

fun Order.toCustomerJson(): JsonObject = buildJsonObject {
    put("id", id)
    put("checkoutSessionId", checkoutSessionId)
    put("status", status.name)
    put("createdAt", createdAt.toString())
    put("snapshot", snapshot.toJson())
    paymentId?.let { put("paymentId", it) }
    paidCurrency?.let { put("paidCurrency", it) }
    amountPaidMinor?.let { put("amountPaidMinor", it) }
}

fun Order.toJson(): JsonObject = buildJsonObject {
    toCustomerJson().forEach { (key, value) -> put(key, value) }
    paidAt?.let { put("paidAt", it.toString()) }
    invoiceNumber?.let { put("invoiceNumber", it) }
    put("userId", userId?.toString()?.let(::JsonPrimitive) ?: JsonNull)
}

fun OrderShipmentBooking.toJson(): JsonObject = buildJsonObject {
    put("originKey", originKey)
    put("status", status)
    details?.let { put("booking", Json.encodeToJsonElement(domain.order.ShipmentBookingDetails.serializer(), it)) }
    reason?.let { put("reason", it) }
}
