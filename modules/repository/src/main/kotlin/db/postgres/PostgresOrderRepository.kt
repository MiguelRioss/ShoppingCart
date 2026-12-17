package db.postgres

import db.OrderRepository
import domain.order.*
import java.sql.ResultSet
import java.util.UUID
import kotlinx.serialization.json.*

class PostgresOrderRepository(private val database: Database) : OrderRepository {
    override fun claimShipmentBooking(checkoutId: String, originKey: String): Boolean = database.getConnection().use { connection ->
        connection.prepareStatement("INSERT INTO shipment_bookings (checkout_session_id,origin_key,status) VALUES (?,?,'BOOKING') ON CONFLICT DO NOTHING").use {
            it.setString(1, checkoutId); it.setString(2, originKey); it.executeUpdate() == 1
        }
    }
    override fun completeShipmentBooking(checkoutId: String, originKey: String, booking: ShipmentBookingDetails) {
        database.getConnection().use { connection ->
            connection.prepareStatement("UPDATE shipment_bookings SET status='BOOKED',booking=?::jsonb,error_message=NULL,updated_at=CURRENT_TIMESTAMP WHERE checkout_session_id=? AND origin_key=? AND status='BOOKING'").use {
                it.setString(1, json.encodeToString(ShipmentBookingDetails.serializer(), booking)); it.setString(2, checkoutId); it.setString(3, originKey)
                check(it.executeUpdate() == 1) { "Shipment booking claim is missing or already finalized" }
            }
        }
    }
    override fun failShipmentBooking(checkoutId: String, originKey: String, reason: String) {
        database.getConnection().use { connection ->
            connection.prepareStatement("UPDATE shipment_bookings SET status='NEEDS_REVIEW',error_message=?,updated_at=CURRENT_TIMESTAMP WHERE checkout_session_id=? AND origin_key=? AND status='BOOKING'").use {
                it.setString(1, reason.take(1000)); it.setString(2, checkoutId); it.setString(3, originKey); it.executeUpdate()
            }
        }
    }
    override fun findShipmentBookings(checkoutId: String): List<OrderShipmentBooking> =
        database.getConnection().use { connection ->
            connection.prepareStatement("SELECT origin_key,status,booking,error_message FROM shipment_bookings WHERE checkout_session_id=? ORDER BY origin_key").use { statement ->
                statement.setString(1, checkoutId)
                statement.executeQuery().use { rows -> buildList {
                    while (rows.next()) add(OrderShipmentBooking(
                        rows.getString("origin_key"), rows.getString("status"),
                        rows.getString("booking")?.let { json.decodeFromString(ShipmentBookingDetails.serializer(), it) },
                        rows.getString("error_message")
                    ))
                } }
            }
        }

    override fun invoiceNumberForOrder(orderId: String): String = database.getConnection().use { connection ->
        connection.prepareStatement("UPDATE orders SET invoice_number = nextval('order_invoice_number_seq') WHERE id::text = ? AND status = 'PAID' AND invoice_number IS NULL RETURNING invoice_number").use { statement ->
            statement.setString(1, orderId)
            statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) }
        }
        connection.prepareStatement("SELECT invoice_number, status FROM orders WHERE id::text = ?").use { statement ->
            statement.setString(1, orderId)
            statement.executeQuery().use { rows ->
                require(rows.next()) { "Order not found: $orderId" }
                require(rows.getString("status") == "PAID") { "Invoice number requires a paid order" }
                val number = rows.getLong("invoice_number")
                require(!rows.wasNull()) { "Invoice number could not be assigned" }
                "INV-${number.toString().padStart(10, '0')}"
            }
        }
    }
    override fun purchaseOrderNumberForOrder(orderId: String): String = database.getConnection().use { connection ->
        connection.prepareStatement("UPDATE orders SET purchase_order_number = nextval('order_purchase_number_seq') WHERE id::text = ? AND status = 'PAID' AND purchase_order_number IS NULL RETURNING purchase_order_number").use { statement ->
            statement.setString(1, orderId)
            statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) }
        }
        connection.prepareStatement("SELECT purchase_order_number, status FROM orders WHERE id::text = ?").use { statement ->
            statement.setString(1, orderId)
            statement.executeQuery().use { rows ->
                require(rows.next()) { "Order not found: $orderId" }
                require(rows.getString("status") == "PAID") { "Purchase order number requires a paid order" }
                val number = rows.getLong("purchase_order_number")
                require(!rows.wasNull()) { "Purchase order number could not be assigned" }
                "PO-${number.toString().padStart(10, '0')}"
            }
        }
    }
    private val json = Json { ignoreUnknownKeys = true }

    override fun findByCheckout(checkoutId: String): Order? =
        readOrders("WHERE checkout_session_id = ?", checkoutId).singleOrNull()

    override fun find(orderId: String): Order? =
        readOrders("WHERE id::text = ?", orderId).singleOrNull()

    override fun create(checkoutId: String, userId: UUID?, snapshot: OrderSnapshot) {
        database.getConnection().use { connection ->
            connection.prepareStatement("INSERT INTO orders (id, checkout_session_id, user_id, snapshot) VALUES (?, ?, ?, ?::jsonb) ON CONFLICT (checkout_session_id) DO NOTHING").use {
                it.setObject(1, UUID.randomUUID()); it.setString(2, checkoutId); it.setObject(3, userId); it.setString(4, json.encodeToString(OrderSnapshot.serializer(), snapshot)); it.executeUpdate()
            }
        }
    }
    override fun updatePayment(checkoutId: String, status: OrderStatus, amountMinor: Long?, currency: String?, paymentId: String?): Boolean =
        database.getConnection().use { connection ->
            connection.prepareStatement("""UPDATE orders SET
                status = CASE WHEN status = 'PAID' THEN status ELSE ? END,
                amount_paid_minor = CASE WHEN ? = 'PAID' THEN ? ELSE amount_paid_minor END,
                paid_currency = CASE WHEN ? = 'PAID' THEN ? ELSE paid_currency END,
                payment_id = COALESCE(?, payment_id),
                paid_at = CASE WHEN ? = 'PAID' THEN COALESCE(paid_at, CURRENT_TIMESTAMP) ELSE paid_at END,
                invoice_number = CASE WHEN ? = 'PAID' THEN COALESCE(invoice_number, nextval('order_invoice_number_seq')) ELSE invoice_number END
                WHERE checkout_session_id = ?""").use {
                it.setString(1, status.name); it.setString(2, status.name); it.setObject(3, amountMinor)
                it.setString(4, status.name); it.setString(5, currency); it.setString(6, paymentId)
                it.setString(7, status.name); it.setString(8, status.name); it.setString(9, checkoutId); it.executeUpdate() > 0
            }
        }
    override fun listAll(): List<Order> = readOrders("ORDER BY created_at DESC, id")

    override fun list(userId: UUID): List<Order> =
        readOrders("WHERE user_id = ? ORDER BY created_at DESC", userId)

    private fun readOrders(clause: String, parameter: Any? = null): List<Order> =
        database.getConnection().use { connection ->
            connection.prepareStatement("SELECT * FROM orders " + clause).use { statement ->
                parameter?.let { statement.setObject(1, it) }
                statement.executeQuery().use { rows -> buildList {
                    while (rows.next()) add(rows.toOrder())
                } }
            }
        }

    private fun ResultSet.toOrder() = Order(
        id = getString("id"),
        checkoutSessionId = getString("checkout_session_id"),
        userId = getObject("user_id", UUID::class.java),
        snapshot = json.decodeFromString(OrderSnapshot.serializer(), getString("snapshot")),
        status = OrderStatus.valueOf(getString("status")),
        createdAt = getTimestamp("created_at").toInstant(),
        paymentId = getString("payment_id"),
        amountPaidMinor = getLong("amount_paid_minor").takeUnless { wasNull() },
        paidCurrency = getString("paid_currency"),
        paidAt = getTimestamp("paid_at")?.toInstant(),
        invoiceNumber = getLong("invoice_number").takeUnless { wasNull() }
            ?.let { "INV-" + it.toString().padStart(10, '0') }
    )
}
