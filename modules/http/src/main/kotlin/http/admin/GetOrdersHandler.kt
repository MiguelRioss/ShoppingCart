package http.admin

import db.OrderRepository
import dto.order.toJson
import http.AuthenticatedRequest
import http.HttpResponse
import http.RequestWithAuthHandler
import kotlinx.serialization.json.*
import services.auth.AuthServiceInterface
import java.util.UUID

/** Lists orders across all customers, exclusively for configured administrators. */
class GetOrdersHandler(
    auth: AuthServiceInterface,
    private val orders: OrderRepository,
    private val adminUserIds: Set<UUID>
) : RequestWithAuthHandler(auth) {
    override fun handleAuthenticated(request: AuthenticatedRequest): HttpResponse {
        if (request.user.id !in adminUserIds) return HttpResponse(403, "{\"message\":\"Administrator access required\"}")
        return try {
            val enriched = orders.listAll().map { order ->
                buildJsonObject {
                    put("id", order.id)
                    put("checkoutSessionId", order.checkoutSessionId)
                    put("userId", order.userId?.toString()?.let(::JsonPrimitive) ?: JsonNull)
                    put("status", order.status.name)
                    put("createdAt", order.createdAt.toString())
                    put("customerEmail", order.snapshot.customerEmail?.let(::JsonPrimitive) ?: JsonNull)
                    put("total", order.snapshot.total?.toPlainString()?.let(::JsonPrimitive) ?: JsonNull)
                    put("currency", order.snapshot.currency?.let(::JsonPrimitive) ?: JsonNull)
                    put("amountPaidMinor", order.amountPaidMinor?.let(::JsonPrimitive) ?: JsonNull)
                    put("paidCurrency", order.paidCurrency?.let(::JsonPrimitive) ?: JsonNull)
                    put("items", order.snapshot.toJson()["items"] ?: JsonArray(emptyList()))
                    put("shipmentBookings", JsonArray(orders.findShipmentBookings(order.checkoutSessionId).map { it.toJson() }))
                }
            }
            HttpResponse(200, buildJsonObject { put("orders", JsonArray(enriched)) }.toString())
        } catch (_: Exception) {
            HttpResponse(503, "{\"message\":\"Unable to load orders\"}")
        }
    }
}
