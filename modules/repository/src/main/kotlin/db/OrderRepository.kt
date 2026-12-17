package db

import domain.order.Order
import domain.order.OrderFulfillment
import domain.order.OrderShipmentBooking
import domain.order.OrderSnapshot
import domain.order.OrderStatus
import domain.order.ShipmentBookingDetails
import java.util.UUID

interface OrderRepository {
    fun findByCheckout(checkoutId: String): Order?
    fun find(orderId: String): Order?
    fun findFulfillment(orderId: String): OrderFulfillment? = find(orderId)?.toOrderFulfillment()
    fun findFulfillmentByCheckout(checkoutId: String): OrderFulfillment? = findByCheckout(checkoutId)?.toOrderFulfillment()

    fun create(checkoutId: String, userId: UUID?, snapshot: OrderSnapshot)
    fun invoiceNumberForOrder(orderId: String): String
    fun purchaseOrderNumberForOrder(orderId: String): String
    fun claimShipmentBooking(checkoutId: String, originKey: String): Boolean
    fun completeShipmentBooking(checkoutId: String, originKey: String, booking: ShipmentBookingDetails)
    fun failShipmentBooking(checkoutId: String, originKey: String, reason: String)
    fun findShipmentBookings(checkoutId: String): List<OrderShipmentBooking>

    /** Returns false if checkout creation has not finished saving the order yet. */
    fun updatePayment(checkoutId: String, status: OrderStatus, amountMinor: Long?, currency: String?, paymentId: String?): Boolean
    fun listAll(): List<Order>
    fun list(userId: UUID): List<Order>
}
