package db.offline

import db.OrderRepository
import domain.order.*
import java.time.Instant
import java.util.UUID

class InMemoryOrderRepository : OrderRepository {
    private val orders = mutableMapOf<String, Order>()
    private var nextInvoiceNumber = 1L
    private val purchaseOrderNumbers = mutableMapOf<String, String>()
    private var nextPurchaseOrderNumber = 1L
    private val shipments = mutableMapOf<Pair<String, String>, OrderShipmentBooking>()

    @Synchronized override fun invoiceNumberForOrder(orderId: String): String =
        requireNotNull(orders[orderId]?.invoiceNumber) { "Invoice number requires a paid order" }

    @Synchronized override fun purchaseOrderNumberForOrder(orderId: String): String {
        require(orders[orderId]?.status == OrderStatus.PAID) { "Purchase order number requires a paid order" }
        return purchaseOrderNumbers.getOrPut(orderId) { "PO-${(nextPurchaseOrderNumber++).toString().padStart(10, '0')}" }
    }

    @Synchronized override fun claimShipmentBooking(checkoutId: String, originKey: String): Boolean {
        if (checkoutId !in orders) return false
        return shipments.putIfAbsent(checkoutId to originKey, OrderShipmentBooking(originKey, "BOOKING")) == null
    }

    @Synchronized override fun completeShipmentBooking(checkoutId: String, originKey: String, booking: ShipmentBookingDetails) {
        val key = checkoutId to originKey
        check(shipments[key]?.status == "BOOKING") { "Shipment booking claim is missing or already finalized" }
        shipments[key] = OrderShipmentBooking(originKey, "BOOKED", booking)
    }

    @Synchronized override fun failShipmentBooking(checkoutId: String, originKey: String, reason: String) {
        val key = checkoutId to originKey
        if (shipments[key]?.status == "BOOKING") {
            shipments[key] = OrderShipmentBooking(originKey, "NEEDS_REVIEW", reason = reason.take(1000))
        }
    }

    @Synchronized override fun findShipmentBookings(checkoutId: String): List<OrderShipmentBooking> =
        shipments.filterKeys { it.first == checkoutId }.values.sortedBy { it.originKey }

    override fun findByCheckout(checkoutId: String): Order? = find(checkoutId)

    @Synchronized override fun find(orderId: String): Order? = orders[orderId]

    @Synchronized override fun create(checkoutId: String, userId: UUID?, snapshot: OrderSnapshot) {
        orders.putIfAbsent(checkoutId, Order(checkoutId, checkoutId, userId, snapshot))
    }

    @Synchronized override fun updatePayment(
        checkoutId: String, status: OrderStatus, amountMinor: Long?, currency: String?, paymentId: String?
    ): Boolean {
        val order = orders[checkoutId] ?: return false
        if (order.status != OrderStatus.PAID) {
            val paid = status == OrderStatus.PAID
            orders[checkoutId] = order.copy(
                status = status,
                paymentId = paymentId ?: order.paymentId,
                amountPaidMinor = amountMinor.takeIf { paid },
                paidCurrency = currency.takeIf { paid },
                paidAt = if (paid) Instant.now() else null,
                invoiceNumber = if (paid) "INV-${(nextInvoiceNumber++).toString().padStart(10, '0')}" else null
            )
        }
        return true
    }

    @Synchronized override fun listAll(): List<Order> = orders.values.sortedByDescending { it.createdAt }

    @Synchronized override fun list(userId: UUID): List<Order> = listAll().filter { it.userId == userId }
}
