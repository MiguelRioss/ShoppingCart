package http.checkout

import domain.order.*

import db.offline.InMemoryOrderRepository
import http.HttpRequest
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.*

class StripeWebhookHandlerTest {
    @Test fun `accepts UK account signature with separate webhook secret`() {
        val orders = InMemoryOrderRepository()
        val checkoutId = "cs_test_${UUID.randomUUID()}"
        orders.create(checkoutId, null, OrderSnapshot())
        val body = """{"type":"checkout.session.completed","data":{"object":{"id":"$checkoutId","payment_status":"paid","amount_total":1000,"currency":"gbp"}}}"""
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec("uk-secret".toByteArray(), "HmacSHA256"))
        val signature = mac.doFinal("1000.$body".toByteArray()).joinToString("") { "%02x".format(it) }
        val request = HttpRequest("POST", "/webhooks/stripe", body, mapOf("Stripe-Signature" to listOf("t=1000,v1=$signature")))
        val handler = StripeWebhookHandler(orders, { "pt-secret" }, { 1000 }, ukSecret = { "uk-secret" })

        repeat(2) { assertEquals(200, handler.handle(request).statusCode) }
        assertEquals(OrderStatus.PAID, orders.findByCheckout(checkoutId)!!.status)
    }

    @Test fun `completed and asynchronous success persist payment idempotently`() {
        for (eventType in listOf("checkout.session.completed", "checkout.session.async_payment_succeeded")) {
            val orders = InMemoryOrderRepository()
            val checkoutId = "cs_test_${UUID.randomUUID()}"
            orders.create(checkoutId, null, OrderSnapshot())
            val body = """{"type":"$eventType","data":{"object":{"id":"$checkoutId","payment_status":"${if (eventType == "checkout.session.completed") "paid" else "unpaid"}","amount_total":15552,"currency":"eur"}}}"""
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec("test-secret".toByteArray(), "HmacSHA256"))
            val signature = mac.doFinal("1000.$body".toByteArray()).joinToString("") { "%02x".format(it) }
            val request = HttpRequest("POST", "/webhooks/stripe", body, mapOf("Stripe-Signature" to listOf("t=1000,v1=$signature")))
            val handler = StripeWebhookHandler(orders, { "test-secret" }, { 1000 })
            repeat(2) { assertEquals(200, handler.handle(request).statusCode) }
            val order = orders.findByCheckout(checkoutId)!!
            assertEquals(OrderStatus.PAID, order.status)
            assertEquals(15552L, order.amountPaidMinor)
            assertEquals("eur", order.paidCurrency)
        }
    }
}
