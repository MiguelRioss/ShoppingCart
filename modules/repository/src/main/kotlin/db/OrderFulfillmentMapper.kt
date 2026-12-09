package db

import ShoppingCartProduct
import domain.cart.ShoppingCart
import domain.checkout.CheckoutDeliveryAddress
import domain.client.ClientContact
import domain.order.OrderFulfillment
import domain.order.OrderShipmentBooking
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal fun JsonObject.toOrderFulfillment(): OrderFulfillment {
    val checkoutId = requiredText("checkoutSessionId")
    require(text("status") == "PAID") { "FedEx shipment booking requires paid order" }
    val snapshot = requiredObject("snapshot")
    val products = snapshot["cartProducts"] as? JsonArray
        ?: throw IllegalArgumentException("Order snapshot cart products are missing")
    val address = snapshot.requiredObject("deliveryAddress")
    val userId = snapshot.text("userId")?.let(UUID::fromString)
    return OrderFulfillment(
        checkoutId = checkoutId,
        cart = ShoppingCart(
            id = UUID.fromString(snapshot.requiredText("cartId")),
            userId = userId,
            dateTime = LocalDateTime.parse(snapshot.requiredText("cartUpdatedAt")),
            products = products.map { entry ->
                val line = entry.jsonObject
                ShoppingCartProduct(
                    productId = line.requiredText("productId").toLong(),
                    squareMeters = line.text("squareMeters")?.toDouble(),
                    amountBoxes = line.text("amountBoxes")?.toInt(),
                    totalPricePerProduct = line.requiredText("totalPricePerProduct").toBigDecimal(),
                    isSample = line.text("isSample")?.toBooleanStrictOrNull() ?: false,
                    sampleUnits = line.text("sampleUnits")?.toInt()
                )
            }
        ),
        deliveryAddress = CheckoutDeliveryAddress(
            company = address.text("company"),
            addressLine1 = address.text("addressLine1"),
            addressLine2 = address.text("addressLine2"),
            townOrCity = address.text("townOrCity"),
            postcode = address.text("postcode"),
            country = address.text("country")
        ),
        contact = ClientContact(
            userId = userId,
            email = snapshot.text("customerEmail"),
            firstName = snapshot.text("customerFirstName"),
            lastName = snapshot.text("customerLastName"),
            phone = snapshot.text("customerPhone")
        ),
        originServiceTypes = (snapshot.requiredObject("shipping")["originServiceTypes"] as? JsonArray)
            ?.map { it.jsonPrimitive.content }.orEmpty()
    )
}

internal fun JsonObject.toOrderShipmentBooking(): OrderShipmentBooking {
    val details = this["booking"] as? JsonObject ?: this
    return OrderShipmentBooking(
        originKey = requiredText("originKey"),
        status = requiredText("status"),
        requestedShippingDate = details.text("requestedShippingDate")?.let {
            runCatching { LocalDate.parse(it) }.getOrNull()
        },
        masterTrackingNumber = details.text("masterTrackingNumber")
    )
}

private fun JsonObject.requiredObject(field: String): JsonObject =
    this[field] as? JsonObject ?: throw IllegalArgumentException("Order snapshot $field is missing")

private fun JsonObject.requiredText(field: String): String =
    text(field) ?: throw IllegalArgumentException("Order snapshot $field is missing")

private fun JsonObject.text(field: String): String? =
    (this[field] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
