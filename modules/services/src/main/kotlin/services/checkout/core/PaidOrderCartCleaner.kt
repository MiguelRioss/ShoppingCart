package services.checkout.core

import db.OrderRepository
import db.ShoppingCartRepository
import java.time.LocalDateTime
import java.util.UUID

/** Retries are safe; only a purchased, unchanged cart is deleted. */
class PaidOrderCartCleaner(private val orders: OrderRepository, private val carts: ShoppingCartRepository) {
    fun clear(checkoutId: String) {
        val snapshot = orders.findByCheckout(checkoutId)?.snapshot ?: return
        val cartId = snapshot.cartId?.let(UUID::fromString) ?: return
        val updatedAt = snapshot.cartUpdatedAt?.let(LocalDateTime::parse) ?: return
        carts.clearCartIfUnchanged(cartId, updatedAt)
    }
}
