    package services.checkout.core

    import PaymentProviderResolver

    import db.offline.InMemoryShoppingCartRepository
    import db.offline.InMemoryOrderRepository
    import domain.cart.ShoppingCart
    import domain.client.ClientContact
    import domain.client.PrivateClient
    import domain.client.BusinessClient
    import domain.client.Client
    import domain.client.VatVerification
    import domain.client.VatVerificationStatus
    import domain.checkout.CheckoutDeliveryAddress
    import domain.checkout.CheckoutSession
    import domain.checkout.CheckoutSessionStatus
    import domain.checkout.CheckoutShippingCharge
    import domain.checkout.CreateCheckoutSessionRequest
    import domain.checkout.payment.CheckoutPaymentRequest
    import domain.checkout.payment.PaymentEvent
    import domain.checkout.payment.PaymentRefund
    import domain.checkout.payment.PaymentWebhookRequest
    import domain.checkout.payment.RefundPaymentRequest
    import java.math.BigDecimal
    import java.time.Instant
    import domain.account.FedExAccount
    import dto.fedex.rate.FedExRateRequest
    import dto.fedex.rate.toJson
    import kotlinx.serialization.json.Json
    import kotlinx.serialization.json.jsonArray
    import kotlinx.serialization.json.jsonObject
    import kotlinx.serialization.json.jsonPrimitive
    import kotlin.test.Test
    import kotlin.test.assertEquals
    import kotlin.test.assertFailsWith
    import kotlin.test.assertTrue
    import productdatabaseaccesslayer.ProductDataAccess
    import services.cart.CartProductInput
    import services.cart.PurchasableProductReader
    import services.cart.ShoppingCartManager
    import services.checkout.payment.core.PaymentProviderInterface
    import domain.checkout.payment.PaymentProviderType
    import services.shipping.rates.ShippingChargeProvider
    import services.shipping.rates.ShipmentShippingChargeProvider
    import services.order.OrderSUT
    import shipment.core.ProviderAccount
    import shipment.core.ProviderAuthToken
    import shipment.core.ProviderCredentials
    import domain.shipment.ShipmentAddress
    import domain.shipment.ShipmentPackage
    import domain.shipment.Shipment
    import domain.shipment.ShipmentRequest
    import domain.shipment.ShipmentRateRequest
    import shipment.core.ShipmentProviderService
    import shipment.core.ShipmentProviderType
    import domain.shipment.ShipmentQuote


    class CheckoutManagerShippingProviderTest {
        @Test
        fun `MC44 one box domestic checkout builds a parcel and reaches payment`() {
            val products = OrderSUT.oneProductOrder(paid = false).catalogue
            val cart = ShoppingCartManager(InMemoryShoppingCartRepository(), products)
            cart.createCart("mc44", listOf(CartProductInput(9091L, 0.5, false)), null)
            var rateRequest: ShipmentRateRequest? = null
            val carrier = object : ShipmentProviderService by FixedShipmentProviderService(emptyList()) {
                override fun getQuotes(request: ShipmentRateRequest): List<ShipmentQuote> {
                    rateRequest = request
                    return listOf(ShipmentQuote(ShipmentProviderType.FEDEX, "FEDEX_PRIORITY", "FedEx", 10.0, "EUR", null))
                }
            }
            val payment = RecordingPaymentProvider()
            val checkout = CheckoutManager(
                shoppingCartService = cart,
                paymentProviderResolver = PaymentProviderResolver(payment, payment),
                shippingChargeProvider = ShipmentShippingChargeProvider(carrier, products),
                purchasableProductReader = PurchasableProductReader(products)
            ).createCheckoutSession(
                CreateCheckoutSessionRequest(
                    sessionId = "mc44",
                    successUrl = "https://example.com/success",
                    cancelUrl = "https://example.com/cancel",
                    shippingCharge = null,
                    deliveryAddress = CheckoutDeliveryAddress(null, "10 Delivery Street", null, "Lisbon", "1000-001", "PT"),
                    client = PrivateClient(ClientContact(email = "buyer@example.com"))
                )
            )

            val rate = requireNotNull(rateRequest)
            assertEquals("PT", rate.from.countryCode)
            assertEquals("PT", rate.to.countryCode)
            val request = FedExRateRequest(FedExAccount("test-account"), rate.from, rate.to, "EUR", rate.packages)
            val shipment = Json.parseToJsonElement(request.toJson()).jsonObject.getValue("requestedShipment").jsonObject
            assertEquals("YOUR_PACKAGING", shipment.getValue("packagingType").jsonPrimitive.content)
            assertEquals("1", shipment.getValue("totalPackageCount").jsonPrimitive.content)
            assertTrue("customsClearanceDetail" !in shipment)
            val parcel = shipment.getValue("requestedPackageLineItems").jsonArray.single().jsonObject
            assertEquals("8.2", parcel.getValue("weight").jsonObject.getValue("value").jsonPrimitive.content)
            val dimensions = parcel.getValue("dimensions").jsonObject
            assertEquals(listOf("30", "30", "20"), listOf("length", "width", "height").map { dimensions.getValue(it).jsonPrimitive.content })
            assertEquals("cs_test_123", checkout.id)
            val lines = requireNotNull(payment.lastRequest).lineItems
            assertEquals(1, lines.single { it.productId == 9091L }.quantity)
            assertEquals(BigDecimal("11.00"), lines.single { it.productId == 0L }.amountTotal)
        }

        @Test
        fun `UK consumer checkout quotes half a square metre and calculates VAT in EUR in sandbox`() {
            org.junit.jupiter.api.Assumptions.assumeTrue(System.getenv("RUN_UK_CHECKOUT_SANDBOX") == "true")
            check(config.ShippingProviderConfig.mode() == config.ShippingMode.SANDBOX)
            val stripeKey = requireNotNull(System.getenv("STRIPE_UK_SECRET_KEY"))
            check(stripeKey.startsWith("sk_test_"))
            val stripe = services.checkout.payment.stripe.StripePaymentProvider(
                services.checkout.payment.stripe.StripeConfig(stripeKey, "https://api.stripe.com/v1/checkout/sessions")
            )
            val products = shippingProductDataAccess()
            val carts = ShoppingCartManager(InMemoryShoppingCartRepository(), products)
            carts.createCart("uk-consumer-test", listOf(CartProductInput(productId = 9278L, quantityM2 = 0.5, isSample = false)), null)
            val checkout = CheckoutManager(
                shoppingCartService = carts,
                paymentProviderResolver = PaymentProviderResolver(stripe, stripe),
                shippingChargeProvider = ShipmentShippingChargeProvider(
                    services.shipping.AccountRoutingShippingProvider(), products
                ),
                purchasableProductReader = PurchasableProductReader(products)
            )
            val session = checkout.createCheckoutSession(
                CreateCheckoutSessionRequest(
                    sessionId = "uk-consumer-test",
                    successUrl = "https://example.com/success",
                    cancelUrl = "https://example.com/cancel",
                    shippingCharge = null,
                    deliveryAddress = CheckoutDeliveryAddress(null, "10 Test Street", null, "London", "SW1A 1AA", "GB"),
                    client = PrivateClient(ClientContact(email = "uk-checkout@example.test", firstName = "Test", lastName = "Buyer"))
                )
            )
            val response = java.net.http.HttpClient.newHttpClient().send(
                java.net.http.HttpRequest.newBuilder(java.net.URI.create("https://api.stripe.com/v1/checkout/sessions/${session.id}"))
                    .timeout(java.time.Duration.ofSeconds(20))
                    .header("Authorization", "Bearer $stripeKey").GET().build(),
                java.net.http.HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(200, response.statusCode())
            val result = kotlinx.serialization.json.Json.parseToJsonElement(response.body()).jsonObject
            assertEquals("false", result.getValue("livemode").jsonPrimitive.content)
            assertEquals("eur", result.getValue("currency").jsonPrimitive.content)
            assertEquals("complete", result.getValue("automatic_tax").jsonObject.getValue("status").jsonPrimitive.content)
            assertEquals("unpaid", result.getValue("payment_status").jsonPrimitive.content)
            val totals = result.getValue("total_details").jsonObject
            val goods = result.getValue("amount_subtotal").jsonPrimitive.content.toLong()
            val shipping = totals.getValue("amount_shipping").jsonPrimitive.content.toLong()
            val tax = totals.getValue("amount_tax").jsonPrimitive.content.toLong()
            val total = result.getValue("amount_total").jsonPrimitive.content.toLong()
            assertTrue(shipping > 0)
            assertTrue(tax > 0)
            assertEquals(goods + shipping + tax, total)
            println("UK sandbox checkout in EUR minor units: goods=$goods shipping=$shipping tax=$tax total=$total")
        }

        @Test
        fun `checkout forwards VAT only for verified eligible business shipments`() {
            val contact = ClientContact(email = "buyer@example.test")
            val germanBusiness = BusinessClient(contact, "Test Company", "DE123456789")
            val valid = VatVerificationStatus.VALID
            data class Scenario(
                val destination: String,
                val client: Client = germanBusiness,
                val origins: Set<String> = setOf("PT"),
                val viesResult: VatVerificationStatus? = valid,
                val forwardedNumber: String? = null
            )
            val scenarios = listOf(
                Scenario("DE", forwardedNumber = "DE123456789"),
                Scenario("FR", germanBusiness.copy(vatNumber = "FR12345678901"), forwardedNumber = "FR12345678901"),
                Scenario("GR", germanBusiness.copy(vatNumber = "EL123456789"), forwardedNumber = "EL123456789"),
                Scenario("DE", viesResult = VatVerificationStatus.INVALID),
                Scenario("DE", viesResult = VatVerificationStatus.UNAVAILABLE),
                Scenario("DE", germanBusiness.copy(vatNumber = null), viesResult = null),
                Scenario("DE", PrivateClient(contact), viesResult = null),
                Scenario("PT", viesResult = null),
                Scenario("GB", viesResult = null),
                Scenario("FR"),
                Scenario("DE", origins = setOf("PT", "ES")),
                Scenario("DE", origins = emptySet())
            )
            val products = shippingProductDataAccess()
            val carts = ShoppingCartManager(InMemoryShoppingCartRepository(), products)
            carts.createCart("vat-test", listOf(CartProductInput(productId = 9278L, quantityM2 = 0.5, isSample = false)), null)

            for (scenario in scenarios) {
                val payment = RecordingPaymentProvider()
                val orders = InMemoryOrderRepository()
                val checkedNumbers = mutableListOf<String>()
                val checkout = CheckoutManager(
                    shoppingCartService = carts,
                    paymentProviderResolver = PaymentProviderResolver(payment, payment),
                    purchasableProductReader = PurchasableProductReader(products),
                    orderService = services.order.OrderManager(orders),
                    vatVerifier = { number ->
                        checkedNumbers.add(number)
                        VatVerification(number, requireNotNull(scenario.viesResult), Instant.EPOCH)
                    }
                )
                val session = checkout.createCheckoutSession(
                    CreateCheckoutSessionRequest(
                        sessionId = "vat-test",
                        successUrl = "https://example.com/success",
                        cancelUrl = "https://example.com/cancel",
                        shippingCharge = CheckoutShippingCharge(
                            "FEDEX", "Shipping", BigDecimal.TEN, "eur", originCountries = scenario.origins
                        ),
                        deliveryAddress = CheckoutDeliveryAddress(null, "Test Street 1", null, "Test City", "10000", scenario.destination),
                        client = scenario.client
                    )
                )
                val expectedLookups = if (scenario.viesResult == null) emptyList() else {
                    listOf(requireNotNull((scenario.client as BusinessClient).vatNumber))
                }
                val snapshot = requireNotNull(orders.snapshotForCheckout(session.id))
                assertEquals(expectedLookups, checkedNumbers, scenario.toString())
                assertEquals(scenario.forwardedNumber, requireNotNull(payment.lastRequest).euVatNumber, scenario.toString())
                assertEquals(
                    scenario.viesResult?.name,
                    snapshot["vatVerification"]?.jsonObject?.get("status")?.jsonPrimitive?.content,
                    scenario.toString()
                )
            }
        }

        @Test
        fun `checkout sends products sample and shipping to payment provider in euros`() {
            val productDataAccess =
                shippingProductDataAccess()
            val shoppingCartService =
                ShoppingCartManager(
                    shoppingCartRepository = InMemoryShoppingCartRepository(),
                    productDataAccess = productDataAccess
                )

            shoppingCartService.createCart(
                sessionId = "mixed-currency-session",
                products =
                    listOf(
                        CartProductInput(
                            productId = 9278L,
                            quantityM2 = 0.5,
                            isSample = false
                        ),
                        CartProductInput(
                            productId = 9278L,
                            quantityM2 = null,
                            isSample = true,
                            sampleUnits = 1
                        )
                    ),
                userId = null
            )

            val paymentProvider =
                RecordingPaymentProvider()
            val checkoutManager =
                CheckoutManager(
                    shoppingCartService = shoppingCartService,
                    paymentProviderResolver = PaymentProviderResolver(paymentProvider, paymentProvider),
                    shippingChargeProvider =
                        ShipmentShippingChargeProvider(
                            shipmentProvider =
                                FixedShipmentProviderService(
                                    listOf(
                                        ShipmentQuote(
                                            ShipmentProviderType.FEDEX,
                                            "FEDEX_GBP",
                                            "FedEx GBP",
                                            10.0,
                                            "GBP",
                                            "2026-09-22"
                                        ),
                                        ShipmentQuote(
                                            ShipmentProviderType.FEDEX,
                                            "FEDEX_EUR",
                                            "FedEx EUR",
                                            25.0,
                                            "EUR",
                                            "2026-09-23"
                                        )
                                    )
                                ),
                            productDataAccess = productDataAccess
                        ),
                    purchasableProductReader =
                        PurchasableProductReader(productDataAccess)
                )

            checkoutManager.createCheckoutSession(
                CreateCheckoutSessionRequest(
                    sessionId = "mixed-currency-session",
                    successUrl = "https://example.com/success",
                    cancelUrl = "https://example.com/cancel",
                    client = PrivateClient(ClientContact(email = "buyer@example.com")),
                    shippingCharge = null,
                    deliveryAddress =
                        domain.checkout.CheckoutDeliveryAddress(
                            company = null,
                            addressLine1 = "10 Delivery Street",
                            addressLine2 = null,
                            townOrCity = "Lisbon",
                            postcode = "1000-001",
                            country = "PT"
                        )
                )
            )

            val lineItems =
                requireNotNull(paymentProvider.lastRequest).lineItems

            assertEquals(3, lineItems.size)
            assertTrue(
                lineItems.all {
                    it.currency == "eur"
                }
            )

            val shippingLine =
                lineItems.single {
                    it.productId == 0L
                }

            assertEquals("FedEx EUR", shippingLine.name)
            assertEquals(BigDecimal("27.50"), shippingLine.amountTotal)
        }

        @Test
        fun `createCheckoutSession uses shipping provider when request has no shipping charge`() {
            val productDataAccess =
                checkoutProductDataAccess()

            val shoppingCartService =
                ShoppingCartManager(
                    shoppingCartRepository = InMemoryShoppingCartRepository(),
                    productDataAccess = productDataAccess
                )

            shoppingCartService.createCart(
                sessionId = "session-123",
                products = listOf(CartProductInput(
                    productId = 9278L,
                    quantityM2 = 0.5,
                    isSample = false
                )),
                userId = null
            )

            val paymentProvider =
                RecordingPaymentProvider()

            val checkoutManager =
                CheckoutManager(
                    shoppingCartService = shoppingCartService,
                    paymentProviderResolver = PaymentProviderResolver(paymentProvider, paymentProvider),
                    shippingChargeProvider =
                        FixedShippingChargeProvider(
                            CheckoutShippingCharge(
                                serviceType = "FEDEX_PRIORITY",
                                serviceName = "FedEx Priority",
                                amountTotal = BigDecimal("25.00"),
                                currency = "eur",
                                estimatedDeliveryDate = "2026-09-15",
                                originalAmount = BigDecimal("25.00"),
                                originalCurrency = "EUR"
                            )
                        ),
                    purchasableProductReader = PurchasableProductReader(productDataAccess)
                )

            checkoutManager.createCheckoutSession(
                CreateCheckoutSessionRequest(
                    sessionId = "session-123",
                    successUrl = "https://example.com/success",
                    cancelUrl = "https://example.com/cancel",
                    client = PrivateClient(ClientContact(email = "buyer@example.com")),
                    shippingCharge = null,
                    deliveryAddress =
                        domain.checkout.CheckoutDeliveryAddress(
                            company = null,
                            addressLine1 = "10 Delivery Street",
                            addressLine2 = null,
                            townOrCity = "Lisbon",
                            postcode = "1000-001",
                            country = "PT"
                        )
                )
            )

            val request =
                requireNotNull(paymentProvider.lastRequest)

            assertEquals(2, request.lineItems.size)
            assertTrue(request.lineItems.any { it.productId == 9278L })

            val shippingLine =
                request.lineItems.single { it.productId == 0L }

            assertEquals("FedEx Priority", shippingLine.name)
            assertEquals(BigDecimal("25.00"), shippingLine.amountTotal)
            assertEquals("eur", shippingLine.currency)
        }

        @Test
        fun `createCheckoutSession fails when shipping provider needs delivery address and none is supplied`() {
            val productDataAccess =
                checkoutProductDataAccess()

            val shoppingCartService =
                ShoppingCartManager(
                    shoppingCartRepository = InMemoryShoppingCartRepository(),
                    productDataAccess = productDataAccess
                )

            shoppingCartService.createCart(
                sessionId = "session-123",
                products = listOf(CartProductInput(
                    productId = 9278L,
                    quantityM2 = 0.5,
                    isSample = false
                )),
                userId = null
            )

            val checkoutManager =
                CheckoutManager(
                    shoppingCartService = shoppingCartService,
                    paymentProviderResolver = PaymentProviderResolver(RecordingPaymentProvider(), RecordingPaymentProvider()),
                    shippingChargeProvider =
                        FixedShippingChargeProvider(
                            CheckoutShippingCharge(
                                serviceType = "FEDEX_PRIORITY",
                                serviceName = "FedEx Priority",
                                amountTotal = BigDecimal("25.00"),
                                currency = "eur"
                            )
                        ),
                    purchasableProductReader = PurchasableProductReader(productDataAccess)
                )

            val error =
                assertFailsWith<IllegalArgumentException> {
                    checkoutManager.createCheckoutSession(
                        CreateCheckoutSessionRequest(
                            sessionId = "session-123",
                            successUrl = "https://example.com/success",
                            cancelUrl = "https://example.com/cancel",
                            client = PrivateClient(ClientContact(email = "buyer@example.com")),
                            shippingCharge = null,
                            deliveryAddress = null
                        )
                    )
                }

            assertEquals(
                "deliveryAddress is required when shippingCharge is not supplied",
                error.message
            )
        }

        @Test
        fun `createCheckoutSession fails when shipping charge is missing and shipping provider is not configured`() {
            val productDataAccess =
                checkoutProductDataAccess()

            val shoppingCartService =
                ShoppingCartManager(
                    shoppingCartRepository = InMemoryShoppingCartRepository(),
                    productDataAccess = productDataAccess
                )

            shoppingCartService.createCart(
                sessionId = "session-123",
                products = listOf(CartProductInput(
                    productId = 9278L,
                    quantityM2 = 0.5,
                    isSample = false
                )),
                userId = null
            )

            val checkoutManager =
                CheckoutManager(
                    shoppingCartService = shoppingCartService,
                    paymentProviderResolver = PaymentProviderResolver(RecordingPaymentProvider(), RecordingPaymentProvider()),
                    shippingChargeProvider = null,
                    purchasableProductReader = PurchasableProductReader(productDataAccess)
                )

            val error =
                assertFailsWith<IllegalArgumentException> {
                    checkoutManager.createCheckoutSession(
                        CreateCheckoutSessionRequest(
                            sessionId = "session-123",
                            successUrl = "https://example.com/success",
                            cancelUrl = "https://example.com/cancel",
                            client = PrivateClient(ClientContact(email = "buyer@example.com")),
                            shippingCharge = null,
                            deliveryAddress =
                                domain.checkout.CheckoutDeliveryAddress(
                                    company = null,
                                    addressLine1 = "10 Delivery Street",
                                    addressLine2 = null,
                                    townOrCity = "Lisbon",
                                    postcode = "1000-001",
                                    country = "PT"
                                )
                        )
                    )
                }

            assertEquals(
                "shippingChargeProvider is required when shippingCharge is not supplied",
                error.message
            )
        }

        private fun checkoutProductDataAccess(): ProductDataAccess =
            object : ProductDataAccess {
                override fun getAllProducts(): String {
                    TODO("Not yet implemented")
                }

                override fun getPurchasableProducts(): String {
                    TODO("Not yet implemented")
                }

                override fun getProductById(productId: Long): String =
                    """
                    {
                      "id": $productId,
                      "title": "Azure Tide MC52",
                      "image": "https://example.com/tile.png",
                      "for_sale": true,
                      "purchase_information": {
                        "order": {
                          "m2_per_box": "0.5",
                          "client_price_per_m2": "150"
                        }
                      }
                    }
                    """.trimIndent()

                override fun getProductBySlug(productSlug: String): String {
                    TODO("Not yet implemented")
                }
            }

        private fun shippingProductDataAccess(): ProductDataAccess =
            object : ProductDataAccess {
                override fun getAllProducts(): String = "[]"

                override fun getPurchasableProducts(): String = "[]"

                override fun getProductBySlug(productSlug: String): String = "{}"

                override fun getProductById(productId: Long): String =
                    productJson(productId)

                override fun getProductDetailsById(productId: Long): String =
                    productJson(productId)

                private fun productJson(productId: Long): String =
                    """
                    {
                      "id": $productId,
                      "title": "Azure Tide MC52",
                      "image": "https://example.com/tile.png",
                      "supplier": {
                        "address_2": "Rua da Vidoeira 1",
                        "city_collection": "Albergaria dos Doze",
                        "post_code_collection": "3100-097",
                        "country_collection": "Portugal"
                      },
                      "purchase_information": {
                        "sample": {
                          "sample_available": true,
                          "sample_price": "20.00",
                          "sample_max_quantity": "3",
                          "sample_length": "11",
                          "sample_width": "11",
                          "sample_thickness": "0.9",
                          "sample_packed_weight": "200"
                        },
                        "order": {
                          "m2_per_box": "0.5",
                          "client_price_per_m2": "150"
                        },
                        "shipping": {
                          "packing_size": [
                            {
                              "quantity": "0.5",
                              "packed_weight": "8.2",
                              "length": "30",
                              "width": "30",
                              "height": "20"
                            }
                          ]
                        },
                        "tax_freight_and_customs": {
                          "customs_description": "Handmade ceramic tiles",
                          "country_of_origin": "Portugal"
                        }
                      }
                    }
                    """.trimIndent()
            }

        private class FixedShippingChargeProvider(
            private val charge: CheckoutShippingCharge
        ) : ShippingChargeProvider {

            override fun calculateShipping(
                cart: ShoppingCart,
                destination: ShipmentAddress
            ): CheckoutShippingCharge =
                charge
        }

        private class FixedShipmentProviderService(
            private val quotes: List<ShipmentQuote>
        ) : ShipmentProviderService {
            override val type: ShipmentProviderType =
                ShipmentProviderType.FEDEX

            override val account: ProviderAccount =
                ProviderAccount("test-account", "PT")

            override val credentials: ProviderCredentials =
                ProviderCredentials("test-client", "test-secret")

            override fun login(): ProviderAuthToken =
                ProviderAuthToken("test-token")

            override fun createShipment(request: ShipmentRequest): Shipment =
                error("Shipment creation is not used by this checkout test")

            override fun getQuotes(request: ShipmentRateRequest): List<ShipmentQuote> =
                quotes
        }

        private class RecordingPaymentProvider : PaymentProviderInterface {

            override val type: PaymentProviderType =
                PaymentProviderType.STRIPE

            var lastRequest: CheckoutPaymentRequest? = null

            override fun createCheckoutSession(
                request: CheckoutPaymentRequest
            ): CheckoutSession {
                lastRequest = request

                return CheckoutSession(
                    id = "cs_test_123",
                    provider = type,
                    status = CheckoutSessionStatus.CREATED,
                    url = "https://checkout.example/cs_test_123"
                )
            }

            override fun getCheckoutSession(
                checkoutSessionId: String
            ): CheckoutSession =
                error("Not used in this test")

            override fun capturePayment(
                paymentId: String
            ): CheckoutSession =
                error("Not used in this test")

            override fun refundPayment(
                request: RefundPaymentRequest
            ): PaymentRefund =
                error("Not used in this test")

            override fun parseWebhook(
                request: PaymentWebhookRequest
            ): PaymentEvent =
                error("Not used in this test")
        }
    }
