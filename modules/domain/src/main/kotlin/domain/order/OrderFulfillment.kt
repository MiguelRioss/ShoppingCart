package domain.order

import domain.cart.ShoppingCart
import domain.checkout.CheckoutDeliveryAddress
import domain.client.ClientContact
import java.time.LocalDate

/** Checkout-time details used to book a shipment for a paid order. */
data class OrderFulfillment(
    val checkoutId: String,
    val cart: ShoppingCart,
    val deliveryAddress: CheckoutDeliveryAddress,
    val contact: ClientContact,
    val originServiceTypes: List<String>
)

data class OrderShipmentBooking(
    val originKey: String,
    val status: String,
    val requestedShippingDate: LocalDate?,
    val masterTrackingNumber: String?
)
