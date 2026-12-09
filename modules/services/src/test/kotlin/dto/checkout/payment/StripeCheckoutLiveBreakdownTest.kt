package dto.checkout.payment.stripe

import domain.client.ClientContact
import domain.client.BusinessClient
import domain.client.PrivateClient

import config.Environment
import domain.checkout.CheckoutLineItem
import domain.checkout.CheckoutDeliveryAddress
import domain.checkout.payment.CheckoutPaymentRequest
import java.math.BigDecimal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import services.checkout.payment.stripe.StripeConfig
import services.checkout.payment.stripe.StripePaymentProvider
import kotlin.test.assertEquals

class StripeCheckoutLiveBreakdownTest {
    @Test
    fun `Stripe sandbox calculates zero VAT for an eligible EU business shipment`() {
        val key = Environment.get("STRIPE_PT_SECRET_KEY")
        assumeTrue(key?.startsWith("sk_test_") == true)
        val provider = StripePaymentProvider(StripeConfig(key!!, "https://api.stripe.com/v1/checkout/sessions"))
        val client = BusinessClient(
            contact = ClientContact(email = "b2b-test@example.test", firstName = "Test", lastName = "Buyer"),
            companyName = "Sandbox Company",
            vatNumber = "DE123456789"
        )
        // Stripe's example VAT ID simulates a verified input at the payment adapter boundary.
        val request = CheckoutPaymentRequest(
            cartId = "eu-vat-test-${java.util.UUID.randomUUID()}",
            sessionId = "eu-vat-test",
            successUrl = "https://example.com/success",
            cancelUrl = "https://example.com/cancel",
            destinationCountry = "DE",
            deliveryAddress = CheckoutDeliveryAddress(null, "Alexanderplatz 1", null, "Berlin", "10178", "DE"),
            lineItems = listOf(
                CheckoutLineItem(1, "Test product", 1, BigDecimal("90.00")),
                CheckoutLineItem(0, "Shipping", 1, BigDecimal("35.07"))
            ),
            client = client
        )
        val taxable = provider.createCheckoutSession(request)
        val business = provider.createCheckoutSession(request.copy(euVatNumber = client.vatNumber))
        val http = HttpClient.newHttpClient()
        fun readStripe(path: String) = http.send(
            HttpRequest.newBuilder(URI.create("https://api.stripe.com/v1/$path"))
                .header("Authorization", "Bearer $key").GET().build(),
            HttpResponse.BodyHandlers.ofString()
        ).let {
            assertEquals(200, it.statusCode())
            Json.parseToJsonElement(it.body()).jsonObject
        }
        val control = readStripe("checkout/sessions/${taxable.id}")
        val result = readStripe("checkout/sessions/${business.id}")
        val controlTax = control.getValue("total_details").jsonObject.getValue("amount_tax").jsonPrimitive.content.toLong()
        kotlin.test.assertTrue(controlTax > 0, "The German sandbox control must collect VAT")
        val businessTax = result.getValue("total_details").jsonObject.getValue("amount_tax").jsonPrimitive.content.toLong()
        assertEquals("complete", result.getValue("automatic_tax").jsonObject.getValue("status").jsonPrimitive.content)
        assertEquals(0L, businessTax)
        assertEquals("12507", result.getValue("amount_total").jsonPrimitive.content)
        println("Stripe sandbox VAT in euro cents: without eligible VAT ID=$controlTax, with eligible VAT ID=$businessTax")
        val customerId = result.getValue("customer").jsonPrimitive.content
        val taxId = readStripe("customers/$customerId/tax_ids").getValue("data").jsonArray.single().jsonObject
        assertEquals("eu_vat", taxId.getValue("type").jsonPrimitive.content)
        assertEquals(client.vatNumber, taxId.getValue("value").jsonPrimitive.content)
    }

    @Test
    fun `registered customer address removes shipping form and calculates VAT`() {
        val key = Environment.get("STRIPE_PT_SECRET_KEY")
        assumeTrue(key?.startsWith("sk_test_") == true)
        val provider = StripePaymentProvider(StripeConfig(key!!, "https://api.stripe.com/v1/checkout/sessions"))
        val checkout = provider.createCheckoutSession(CheckoutPaymentRequest(
            cartId = "address-prefill-${java.util.UUID.randomUUID()}",
            sessionId = "address-prefill-test",
            successUrl = "https://example.com/success",
            cancelUrl = "https://example.com/cancel",
            client = PrivateClient(ClientContact(email = "address-test@example.com", firstName = "Test", lastName = "Buyer")),
            destinationCountry = "PT",

            deliveryAddress = CheckoutDeliveryAddress(null, "Rua de Teste 1", null, "Lisboa", "1000-001", "PT"),
            lineItems = listOf(
                CheckoutLineItem(1, "Test product", 1, BigDecimal("100.00")),
                CheckoutLineItem(0, "Shipping", 1, BigDecimal("10.00"))
            )
        ))
        val response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create("https://api.stripe.com/v1/checkout/sessions/${checkout.id}"))
                .header("Authorization", "Bearer $key").GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(200, response.statusCode(), response.body())
        val session = Json.parseToJsonElement(response.body()).jsonObject
        assertEquals("true", session.getValue("automatic_tax").jsonObject.getValue("enabled").jsonPrimitive.content)
        assertEquals("null", session.getValue("shipping_address_collection").toString())
        assertEquals("1000", session.getValue("total_details").jsonObject.getValue("amount_shipping").jsonPrimitive.content)
        assertEquals("2530", session.getValue("total_details").jsonObject.getValue("amount_tax").jsonPrimitive.content)
        assertEquals("13530", session.getValue("amount_total").jsonPrimitive.content)
        val customerId = session.getValue("customer").jsonPrimitive.content
        val customerResponse = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create("https://api.stripe.com/v1/customers/$customerId"))
                .header("Authorization", "Bearer $key").GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(200, customerResponse.statusCode())
        val customer = Json.parseToJsonElement(customerResponse.body()).jsonObject
        assertEquals("Rua de Teste 1", customer.getValue("shipping").jsonObject
            .getValue("address").jsonObject.getValue("line1").jsonPrimitive.content)
    }

    @Test
    fun `Stripe accepts separate product shipping and automatic VAT`() {
        val key = Environment.get("STRIPE_PT_SECRET_KEY")
        assumeTrue(key?.startsWith("sk_test_") == true)
        val request = StripeCheckoutRequest.from(CheckoutPaymentRequest(
            cartId = "vat-breakdown-test",
            sessionId = "vat-breakdown-test",
            successUrl = "https://example.com/success",
            cancelUrl = "https://example.com/cancel",
            destinationCountry = "PT",
            lineItems = listOf(
                CheckoutLineItem(1, "Test product", 1, BigDecimal("100.00")),
                CheckoutLineItem(0, "Shipping", 1, BigDecimal("10.00"))
            )
        ))
        val response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create("https://api.stripe.com/v1/checkout/sessions"))
                .header("Authorization", "Bearer $key")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(request.toFormBody()))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(200, response.statusCode(), response.body())
        val session = Json.parseToJsonElement(response.body()).jsonObject
        assertEquals("true", session.getValue("automatic_tax").jsonObject.getValue("enabled").jsonPrimitive.content)
        assertEquals("10000", session.getValue("amount_subtotal").jsonPrimitive.content)
        assertEquals("1000", session.getValue("total_details").jsonObject.getValue("amount_shipping").jsonPrimitive.content)
        assertEquals(1, session.getValue("shipping_options").jsonArray.size)
    }
}
