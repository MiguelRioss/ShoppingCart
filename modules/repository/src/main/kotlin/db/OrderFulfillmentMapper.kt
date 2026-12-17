package db

import ShoppingCartProduct
import domain.cart.ShoppingCart
import domain.checkout.CheckoutDeliveryAddress
import domain.client.ClientContact
import domain.order.Order
import domain.order.OrderFulfillment
import domain.order.OrderStatus
import java.time.LocalDateTime
import java.util.UUID

internal fun Order.toOrderFulfillment(): OrderFulfillment {
    require(status == OrderStatus.PAID) { "FedEx shipment booking requires paid order" }
    val address = requireNotNull(snapshot.deliveryAddress) { "Order snapshot deliveryAddress is missing" }
    val shipping = requireNotNull(snapshot.shipping) { "Order snapshot shipping is missing" }
    val userId = snapshot.userId?.let(UUID::fromString)
    return OrderFulfillment(
        checkoutId = checkoutSessionId,
        cart = ShoppingCart(
            id = UUID.fromString(requireNotNull(snapshot.cartId)),
            userId = userId,
            dateTime = LocalDateTime.parse(requireNotNull(snapshot.cartUpdatedAt)),
            products = snapshot.cartProducts.map {
                ShoppingCartProduct(it.productId, it.squareMeters, it.amountBoxes,
                    it.totalPricePerProduct, it.isSample, it.sampleUnits)
            }
        ),
        deliveryAddress = CheckoutDeliveryAddress(
            address.company, address.addressLine1, address.addressLine2, address.townOrCity,
            address.postcode, address.country
        ),
        contact = ClientContact(userId, snapshot.customerEmail, snapshot.customerFirstName,
            snapshot.customerLastName, snapshot.customerPhone),
        originServiceTypes = shipping.originServiceTypes
    )
}
