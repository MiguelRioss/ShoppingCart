package http.checkout

import PaymentProviderResolver

import com.sun.net.httpserver.HttpServer
import db.offline.InMemoryShoppingCartRepository
import db.offline.InMemoryOrderRepository
import domain.client.VatVerification
import domain.client.VatVerificationStatus
import http.HttpRequest
import http.auth.RegisterHandler
import http.cart.GetCartHandler
import http.cart.SaveCartHandler
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import services.checkout.core.PaidOrderCartCleaner
import services.order.OrderManager
import services.tax.VatVerifier
import services.user.UserManager
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import productdatabaseaccesslayer.ProductDataAccess
import services.cart.CartProductInput
import services.cart.PurchasableProductReader
import services.cart.ShoppingCartManager
import services.cart.ShoppingCartService
import services.checkout.core.CheckoutManager
import services.checkout.payment.stripe.StripeConfig
import services.checkout.payment.stripe.StripePaymentProvider
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CreateCheckoutHandlerTest {

    private val users = db.offline.InMemoryUserRepository()
    private val authService by lazy {
        val user = services.user.UserManager(users, clock = clock)
            .registerUser("buyer@example.com", "password-123")
        users.saveUser(user.copy(
            firstName = "Test",
            lastName = "Buyer",
            deliveryAddressLine1 = "Account street",
            deliveryTownOrCity = "Lisbon",
            deliveryPostcode = "1000-001",
            deliveryCountry = "PT"
        ))
        services.auth.AuthManager(users, db.offline.InMemoryAuthTokenRepository(), clock = clock)
    }
    private val authHeaders by lazy {
        val token = authService.login("buyer@example.com", "password-123")
        mapOf("Authorization" to listOf("Bearer ${token.token}"))
    }

    private val clock =
        Clock.fixed(
            Instant.parse("2026-08-07T13:30:00Z"),
            ZoneOffset.UTC
        )

    private val productDataAccess =
        object : ProductDataAccess {
            override fun getAllProducts(): String {
                TODO("Not yet implemented")
            }

            override fun getPurchasableProducts(): String {
                TODO("Not yet implemented")
            }

            override fun getProductById(
                productId: Long
            ): String? =
                if (productId == 9278L) {
                    """
                    {
                      "id": 9278,
                      "title": "The Blues – Azure Tide MC52 – Handmade Glazed Ceramic Tile",
                      "image": "https://cms.deferranti.com/product-9278.png",
                      "for_sale": true,
                      "purchase_information": {
                        "order": {
                          "m2_per_box": "0.5",
                          "client_price_per_m2": "150"
                        }
                      }
                    }
                    """.trimIndent()
                } else {
                    null
                }

            override fun getProductBySlug(productSlug: String): String {
                TODO("Not yet implemented")
            }

            override fun getProductDetailsById(
                productId: Long
            ): String? =
                getProductById(
                    productId
                )
        }

    private val purchasableProductReader =
        PurchasableProductReader(
            productDataAccess
        )

    @Test
    fun `business customer keeps guest cart through registration checkout and payment`() =
        runBusinessJourney()

    @Test
    fun `business journey returns zero VAT from Stripe sandbox`() {
        val key = System.getenv("STRIPE_B2B_JOURNEY_TEST_KEY")
        org.junit.jupiter.api.Assumptions.assumeTrue(key?.startsWith("sk_test_") == true)
        runBusinessJourney(requireNotNull(key))
    }

    private fun runBusinessJourney(stripeSandboxKey: String? = null) {
        val cartRepository = InMemoryShoppingCartRepository()
        val shoppingCartService = ShoppingCartManager(cartRepository, productDataAccess, clock)
        val orders = InMemoryOrderRepository()
        val vatChecks = mutableListOf<String>()
        val vatVerifier = VatVerifier { number ->
            vatChecks += number
            VatVerification(number, VatVerificationStatus.VALID, clock.instant())
        }

        val savedCart = SaveCartHandler(shoppingCartService, authService).handle(HttpRequest(
            "POST", "/cart",
            """{"sessionId":"session-123","products":[{"productId":9278,"quantityM2":0.5}]}"""
        ))
        assertEquals(201, savedCart.statusCode, savedCart.body)

        val registration = RegisterHandler(
            UserManager(users, clock = clock, vatVerifier = vatVerifier),
            authService,
            shoppingCartService
        ).handle(HttpRequest("POST", "/register", """
            {
              "email":"business@example.com","password":"password-123","sessionId":"session-123",
              "firstName":"Test","lastName":"Buyer","phone":"+49 151 12345678",
              "customerType":"business","vatNumber":"DE123456789","sameAsDeliveryAddress":false,
              "deliveryAddress":{"company":"Delivery Site","addressLine1":"Account street","townOrCity":"Berlin","postcode":"10115","country":"DE"},
              "invoiceAddress":{"company":"Test Company","addressLine1":"Billing street","townOrCity":"Berlin","postcode":"10117","country":"DE"}
            }
        """.trimIndent()))
        assertEquals(201, registration.statusCode, registration.body)
        val account = Json.parseToJsonElement(registration.body).jsonObject
        val token = account.getValue("token").jsonPrimitive.content
        val headers = mapOf("Authorization" to listOf("Bearer $token"))
        val getCart = GetCartHandler(authService, shoppingCartService)
        val readCart = HttpRequest("GET", "/cart", "", headers = headers)
        assertEquals(200, getCart.handle(readCart).statusCode)
        assertEquals(VatVerificationStatus.VALID, users.getUserByEmail("business@example.com")?.vatVerification?.status)

        val capturedRequest =
            CapturedStripeRequest()
        val capturedCustomer = CapturedStripeRequest()

        val server =
            if (stripeSandboxKey != null) null else
            HttpServer.create(
                InetSocketAddress(0),
                0
            ).apply {

                createContext("/v1/customers") { exchange ->
                    capturedCustomer.body = exchange.requestBody.bufferedReader().use { it.readText() }
                    val responseBody = """{"id":"cus_test_123"}"""
                    exchange.sendResponseHeaders(200, responseBody.toByteArray().size.toLong())
                    exchange.responseBody.use { it.write(responseBody.toByteArray()) }
                }

                createContext(
                    "/v1/checkout/sessions"
                ) { exchange ->

                    capturedRequest.authorization =
                        exchange.requestHeaders.getFirst(
                            "Authorization"
                        )

                    capturedRequest.contentType =
                        exchange.requestHeaders.getFirst(
                            "Content-Type"
                        )

                    capturedRequest.body =
                        exchange.requestBody
                            .bufferedReader()
                            .use {
                                it.readText()
                            }

                    val responseBody =
                        """
                        {
                          "id": "cs_test_123",
                          "status": "open",
                          "url": "https://checkout.stripe.com/c/pay/cs_test_123"
                        }
                        """.trimIndent()

                    exchange.sendResponseHeaders(
                        200,
                        responseBody
                            .toByteArray()
                            .size
                            .toLong()
                    )

                    exchange.responseBody.use {
                        it.write(
                            responseBody.toByteArray()
                        )
                    }
                }

                start()
            }

        try {

            val stripePaymentProvider =
                StripePaymentProvider(
                    config =
                        StripeConfig(
                            secretKey = stripeSandboxKey ?: "sk_test_123",
                            checkoutApiUrl =
                                if (server == null) "https://api.stripe.com/v1/checkout/sessions"
                                else "http://127.0.0.1:${server.address.port}/v1/checkout/sessions"
                        )
                )

            val handler =
                CreateCheckoutHandler(
                    CheckoutManager(
                        shoppingCartService =
                            shoppingCartService,

                        paymentProviderResolver =
                            PaymentProviderResolver(stripePaymentProvider, stripePaymentProvider),

                        shippingChargeProvider = object : services.shipping.rates.ShippingChargeProvider {
                            override fun calculateShipping(
                                cart: domain.cart.ShoppingCart,
                                destination: domain.shipment.ShipmentAddress
                            ): domain.checkout.CheckoutShippingCharge {
                                assertEquals("Account street", destination.addressLine1)
                                assertEquals("DE", destination.countryCode)
                                return domain.checkout.CheckoutShippingCharge(
                                    serviceType = "STANDARD_DELIVERY",
                                    serviceName = "Standard delivery",
                                    amountTotal = java.math.BigDecimal("408.96"),
                                    currency = "eur",
                                    estimatedDeliveryDate = "unavailable",
                                    originalAmount = java.math.BigDecimal("408.96"),
                                    originalCurrency = "USD",
                                    originCountries = setOf("PT")
                                )
                            }
                        },

                        purchasableProductReader =
                            purchasableProductReader,
                        orderService = OrderManager(orders, productDataAccess),
                        vatVerifier = vatVerifier
                    ),
                    authService
                )

            val response =
                handler.handle(
                    HttpRequest(
                        method = "POST",
                        path = "/checkout",
                        headers = headers,
                        body =
                            """
                            {
                              "sessionId": "session-123",
                              "successUrl": "https://example.com/success",
                              "cancelUrl": "https://example.com/cancel"
                            }
                            """.trimIndent()
                    )
                )

            val body =
                Json.parseToJsonElement(
                    response.body
                ).jsonObject

            assertEquals(201, response.statusCode, response.body)
            assertEquals(listOf("DE123456789", "DE123456789"), vatChecks)

            val checkoutId = body.getValue("id").jsonPrimitive.content
            val order = requireNotNull(orders.snapshotForCheckout(checkoutId))
            assertEquals("PENDING_PAYMENT", order.getValue("status").jsonPrimitive.content)
            assertEquals("VALID", order.getValue("vatVerification").jsonObject.getValue("status").jsonPrimitive.content)
            assertEquals("Test Company", order.getValue("billingCustomer").jsonObject.getValue("company").jsonPrimitive.content)

            val amountPaidMinor = if (stripeSandboxKey == null) "48396" else {
                val stripeResponse = java.net.http.HttpClient.newHttpClient().send(
                    java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("https://api.stripe.com/v1/checkout/sessions/$checkoutId")
                    ).timeout(java.time.Duration.ofSeconds(20))
                        .header("Authorization", "Bearer $stripeSandboxKey").GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString()
                )
                assertEquals(200, stripeResponse.statusCode())
                val session = Json.parseToJsonElement(stripeResponse.body()).jsonObject
                assertEquals("false", session.getValue("livemode").jsonPrimitive.content)
                assertEquals("complete", session.getValue("automatic_tax").jsonObject.getValue("status").jsonPrimitive.content)
                val totals = session.getValue("total_details").jsonObject
                assertEquals("40896", totals.getValue("amount_shipping").jsonPrimitive.content)
                assertEquals("0", totals.getValue("amount_tax").jsonPrimitive.content)
                val total = session.getValue("amount_total").jsonPrimitive.content
                assertEquals("48396", total)
                println("Stripe sandbox checkout $checkoutId returned 0 VAT and $total euro cents total")
                total
            }

            val webhookBody = """
                {"type":"checkout.session.completed","data":{"object":{
                  "id":"$checkoutId","payment_status":"paid","amount_total":$amountPaidMinor,"currency":"eur","payment_intent":"pi_test"
                }}}
            """.trimIndent()
            val timestamp = clock.instant().epochSecond
            val secret = "whsec_local_test"
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
            val signature = mac.doFinal("$timestamp.$webhookBody".toByteArray()).joinToString("") { "%02x".format(it) }
            val webhook = StripeWebhookHandler(
                orders, secret = { secret }, now = { timestamp },
                clearPaidCart = PaidOrderCartCleaner(orders, cartRepository)::clear,
                ukSecret = { null }
            )
            val payment = webhook.handle(HttpRequest(
                "POST", "/webhooks/stripe", webhookBody,
                headers = mapOf("Stripe-Signature" to listOf("t=$timestamp,v1=$signature"))
            ))
            assertEquals(200, payment.statusCode, payment.body)
            val paid = requireNotNull(orders.snapshotForCheckout(checkoutId))
            assertEquals("PAID", paid.getValue("status").jsonPrimitive.content)
            assertEquals(amountPaidMinor, paid.getValue("amountPaidMinor").jsonPrimitive.content)
            assertEquals(404, getCart.handle(readCart).statusCode)
            if (stripeSandboxKey != null) return

            val form =
                capturedRequest.formValues()

            assertEquals(
                201,
                response.statusCode
            )

            assertEquals(
                "cs_test_123",
                body["id"]
                    ?.jsonPrimitive
                    ?.content
            )

            assertEquals(
                "stripe",
                body["provider"]
                    ?.jsonPrimitive
                    ?.content
            )

            assertEquals(
                "created",
                body["status"]
                    ?.jsonPrimitive
                    ?.content
            )

            assertEquals(
                "https://checkout.stripe.com/c/pay/cs_test_123",
                body["url"]
                    ?.jsonPrimitive
                    ?.content
            )

            assertEquals(
                "Bearer sk_test_123",
                capturedRequest.authorization
            )

            assertEquals(
                "application/x-www-form-urlencoded",
                capturedRequest.contentType
            )

            assertEquals(
                "payment",
                form["mode"]
            )

            assertEquals(
                "en",
                form["locale"]
            )

            assertEquals(null, form["payment_method_types[0]"])
            assertEquals("true", form["automatic_tax[enabled]"])
            assertEquals("cus_test_123", form["customer"])
            assertNull(form["customer_email"])
            assertNull(form["billing_address_collection"])
            assertNull(form["shipping_address_collection[allowed_countries][0]"])
            val customerForm = capturedCustomer.formValues()
            assertEquals("Test Company", customerForm["name"])
            assertEquals("eu_vat", customerForm["tax_id_data[0][type]"])
            assertEquals("DE123456789", customerForm["tax_id_data[0][value]"])
            assertEquals("Test Buyer", customerForm["shipping[name]"])
            assertEquals("Account street", customerForm["shipping[address][line1]"])
            assertEquals("Berlin", customerForm["shipping[address][city]"])
            assertEquals("10115", customerForm["shipping[address][postal_code]"])
            assertEquals("DE", customerForm["shipping[address][country]"])
            assertEquals("exclusive", form["line_items[0][price_data][tax_behavior]"])
            assertEquals("exclusive", form["shipping_options[0][shipping_rate_data][tax_behavior]"])

            assertEquals(
                "https://example.com/success",
                form["success_url"]
            )

            assertEquals(
                "https://example.com/cancel",
                form["cancel_url"]
            )

            assertEquals("business@example.com", customerForm["email"])

            assertEquals(
                "1",
                form["line_items[0][quantity]"]
            )

            assertEquals(
                "eur",
                form[
                    "line_items[0][price_data][currency]"
                ]
            )

            assertEquals(
                "7500",
                form[
                    "line_items[0][price_data][unit_amount]"
                ]
            )

            assertEquals(
                "The Blues – Azure Tide MC52 – Handmade Glazed Ceramic Tile",
                form[
                    "line_items[0][price_data][product_data][name]"
                ]
            )

            assertEquals(
                "https://cms.deferranti.com/product-9278.png",
                form[
                    "line_items[0][price_data][product_data][images][0]"
                ]
            )

            assertEquals(
                "9278",
                form[
                    "line_items[0][price_data][product_data][metadata][product_id]"
                ]
            )

            assertEquals("fixed_amount", form["shipping_options[0][shipping_rate_data][type]"])
            assertEquals("eur", form["shipping_options[0][shipping_rate_data][fixed_amount][currency]"])
            assertEquals("40896", form["shipping_options[0][shipping_rate_data][fixed_amount][amount]"])
            assertEquals("Standard delivery", form["shipping_options[0][shipping_rate_data][display_name]"])
            assertNull(form["line_items[1][price_data][unit_amount]"])

        } finally {
            server?.stop(0)
        }
    }

    @Test
    fun `returns not found when session cart does not exist`() {

        val shoppingCartService =
            createShoppingCartService()

        val handler =
            CreateCheckoutHandler(
                createCheckoutManager(
                    shoppingCartService
                ),
                authService
            )

        val response =
            handler.handle(
                HttpRequest(
                    method = "POST",
                    path = "/checkout",
                    headers = authHeaders,
                    body =
                        """
                        {
                          "sessionId": "missing-session",
                          "successUrl": "https://example.com/success",
                          "cancelUrl": "https://example.com/cancel"
                        }
                        """.trimIndent()
                )
            )

        val body =
            Json.parseToJsonElement(
                response.body
            ).jsonObject

        assertEquals(
            404,
            response.statusCode
        )

        assertEquals(
            "Shopping cart not found",
            body["message"]
                ?.jsonPrimitive
                ?.content
        )

        assertEquals(
            "No shopping cart exists for sessionId missing-session",
            body["description"]
                ?.jsonPrimitive
                ?.content
        )
    }

    @Test
    fun `returns bad request when checkout square meters are not a multiple of half`() {

        val shoppingCartService =
            createShoppingCartService()

        shoppingCartService.createCart(
            sessionId = "session-123",
            products =
                listOf(
                    CartProductInput(
                        productId = 9278L,
                        quantityM2 = 1.25,
                        isSample = false
                    )
                ),
            userId = null
        )

        val handler =
            CreateCheckoutHandler(
                createCheckoutManager(
                    shoppingCartService
                ),
                authService
            )

        val response =
            handler.handle(
                HttpRequest(
                    method = "POST",
                    path = "/checkout",
                    headers = authHeaders,
                    body =
                        """
                        {
                          "sessionId": "session-123",
                          "successUrl": "https://example.com/success",
                          "cancelUrl": "https://example.com/cancel"
                        }
                        """.trimIndent()
                )
            )

        val body =
            Json.parseToJsonElement(
                response.body
            ).jsonObject

        assertEquals(
            400,
            response.statusCode
        )

        assertEquals(
            "Invalid product quantity",
            body["message"]
                ?.jsonPrimitive
                ?.content
        )

        assertEquals(
            "Product 9278 has 1.25 m2, " +
                    "but checkout quantities must be multiples of 0.5 m2",
            body["description"]
                ?.jsonPrimitive
                ?.content
        )
    }

    @Test
    fun `returns bad request when required fields are missing`() {

        val shoppingCartService =
            createShoppingCartService()

        val handler =
            CreateCheckoutHandler(
                createCheckoutManager(
                    shoppingCartService
                ),
                authService
            )

        val response =
            handler.handle(
                HttpRequest(
                    method = "POST",
                    path = "/checkout",
                    headers = authHeaders,
                    body = "{}"
                )
            )

        assertEquals(
            400,
            response.statusCode
        )
    }

    private fun createShoppingCartService(): ShoppingCartManager =
        ShoppingCartManager(
            InMemoryShoppingCartRepository(),
            productDataAccess,
            clock
        )

    @Test
    fun `checkout requires a valid bearer token before parsing payload`() {
        val handler = CreateCheckoutHandler(createCheckoutManager(createShoppingCartService()), authService)
        for (headers in listOf(emptyMap(), mapOf("Authorization" to listOf("Bearer invalid")))) {
            val response = handler.handle(HttpRequest("POST", "/checkout", "{}", headers = headers))
            assertEquals(401, response.statusCode)
        }
    }

    @Test
    fun `checkout rejects delivery address and shipping charge in payload`() {
        val handler = CreateCheckoutHandler(createCheckoutManager(createShoppingCartService()), authService)
        for (field in listOf("deliveryAddress", "shippingCharge")) {
            val response = handler.handle(HttpRequest(
                "POST", "/checkout",
                """{"sessionId":"session-123","successUrl":"https://example.com/success","cancelUrl":"https://example.com/cancel","$field":{}}""",
                headers = authHeaders
            ))
            assertEquals(400, response.statusCode)
        }
    }

    @Test
    fun `checkout rejects carts belonging to another user`() {
        val carts = createShoppingCartService()
        carts.createCart(
            sessionId = "another-user-session",
            products = listOf(CartProductInput(9278L, 0.5, false)),
            userId = java.util.UUID.randomUUID()
        )
        val handler = CreateCheckoutHandler(createCheckoutManager(carts), authService)
        val response = handler.handle(HttpRequest(
            "POST", "/checkout",
            """{"sessionId":"another-user-session","successUrl":"https://example.com/success","cancelUrl":"https://example.com/cancel"}""",
            headers = authHeaders
        ))
        assertEquals(400, response.statusCode)
    }

    @Test
    fun `checkout requires complete delivery address saved on account`() {
        val headers = authHeaders
        val user = users.getUserByEmail("buyer@example.com")!!
        users.saveUser(user.copy(deliveryPostcode = null))
        val carts = createShoppingCartService()
        carts.createCart("session-123", listOf(CartProductInput(9278L, 0.5, false)), userId = user.id)
        val handler = CreateCheckoutHandler(createCheckoutManager(carts), authService)
        val response = handler.handle(HttpRequest(
            "POST", "/checkout",
            """{"sessionId":"session-123","successUrl":"https://example.com/success","cancelUrl":"https://example.com/cancel"}""",
            headers = headers
        ))
        assertEquals(400, response.statusCode)
    }

    private fun createCheckoutManager(
        shoppingCartService: ShoppingCartService
    ): CheckoutManager =
        CheckoutManager(
            shoppingCartService =
                shoppingCartService,

            paymentProviderResolver =
                PaymentProviderResolver(StripePaymentProvider(
                    config =
                        StripeConfig(
                            secretKey =
                                "sk_test_not_used",

                            checkoutApiUrl =
                                "http://127.0.0.1:1/v1/checkout/sessions"
                        )
                ), StripePaymentProvider(StripeConfig("sk_test_not_used", "http://127.0.0.1:1/v1/checkout/sessions"))),

            purchasableProductReader =
                purchasableProductReader
        )

    private class CapturedStripeRequest {

        var authorization: String? = null

        var contentType: String? = null

        var body: String = ""

        fun formValues(): Map<String, String> =
            body
                .split("&")
                .filter {
                    it.isNotBlank()
                }
                .associate { value ->

                    val parts =
                        value.split(
                            "=",
                            limit = 2
                        )

                    decode(
                        parts[0]
                    ) to
                            decode(
                                parts.getOrElse(1) {
                                    ""
                                }
                            )
                }

        private fun decode(
            value: String
        ): String =
            URLDecoder.decode(
                value,
                StandardCharsets.UTF_8
            )
    }
}
