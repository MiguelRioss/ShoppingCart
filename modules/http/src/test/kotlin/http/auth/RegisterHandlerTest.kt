package http.auth

import db.offline.InMemoryUserRepository
import db.offline.InMemoryAuthTokenRepository
import http.HttpRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import services.auth.AuthManager
import services.user.UserManager
import services.auth.PasswordHasher
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RegisterHandlerTest {
    private val clock = Clock.fixed(Instant.parse("2026-08-07T13:30:00Z"), ZoneOffset.UTC)
    private val completeRegisterJson = """
        {
          "firstName": "Jane",
          "lastName": "Smith",
          "email": " Buyer@Example.com ",
          "password": "password-123",
          "phone": "+351 912 345 678",
          "customerType": "private_customer",
          "deliveryAddress": {
            "addressLine1": "Street and house number",
            "townOrCity": "Lisbon",
            "postcode": "1000-001",
            "country": "Portugal"
          }
        }
    """.trimIndent()

    @Test
    fun `registers a user`() {
        val userRepository = InMemoryUserRepository()
        val authTokenRepository = InMemoryAuthTokenRepository()
        val authService = AuthManager(userRepository, authTokenRepository, clock = clock)
        val handler = RegisterHandler(UserManager(userRepository, clock = clock), authService)

        val response = handler.handle(
            HttpRequest(
                method = "POST",
                path = "/register",
                body = completeRegisterJson
            )
        )
        val responseBody = Json.parseToJsonElement(response.body).jsonObject
        val user = assertNotNull(userRepository.getUserByEmail("buyer@example.com"))

        assertEquals(201, response.statusCode)
        assertNotNull(responseBody["token"]?.jsonPrimitive?.content)
        assertEquals(user.id.toString(), responseBody["userId"]?.jsonPrimitive?.content)
        assertEquals("2026-08-07T14:30", responseBody["expiresAt"]?.jsonPrimitive?.content)
        assertEquals("Jane", user.firstName)
        assertEquals("Smith", user.lastName)
        assertEquals("+351 912 345 678", user.phone)
        assertEquals("PrivateCustomer", user.customerType)
        assertEquals("Street and house number", user.deliveryAddressLine1)
        assertEquals("Lisbon", user.deliveryTownOrCity)
        assertEquals("1000-001", user.deliveryPostcode)
        assertEquals("Portugal", user.deliveryCountry)
        assertTrue(PasswordHasher().matches("password-123", user.passwordHash))
    }

    @Test
    fun `accepts business registration with the company in the billing address`() {
        listOf(true, false).forEach { sameAsDelivery ->
            val userRepository = InMemoryUserRepository()
            val handler = RegisterHandler(
                UserManager(userRepository, clock = clock),
                AuthManager(userRepository, InMemoryAuthTokenRepository(), clock = clock)
            )

            val response = handler.handle(
                HttpRequest(method = "POST", path = "/register", body = businessRegisterJson(sameAsDelivery, "Example Ltd"))
            )

            assertEquals(201, response.statusCode, response.body)
            val user = assertNotNull(userRepository.getUserByEmail("buyer@example.com"))
            assertEquals("Business", user.customerType)
            assertEquals("Example Ltd", user.invoiceCompany)
            assertEquals(if (sameAsDelivery) "Example Ltd" else null, user.deliveryCompany)
        }
    }

    @Test
    fun `rejects business registration with a blank billing company`() {
        listOf(true, false).forEach { sameAsDelivery ->
            val userRepository = InMemoryUserRepository()
            val handler = RegisterHandler(
                UserManager(userRepository, clock = clock),
                AuthManager(userRepository, InMemoryAuthTokenRepository(), clock = clock)
            )

            val response = handler.handle(
                HttpRequest(method = "POST", path = "/register", body = businessRegisterJson(sameAsDelivery, " "))
            )

            assertEquals(400, response.statusCode)
            val address = if (sameAsDelivery) "delivery" else "invoice"
            assertTrue(response.body.contains("Company name is required in the $address address"))
        }
    }

    private fun businessRegisterJson(sameAsDelivery: Boolean, company: String): String {
        val account = Json.parseToJsonElement(completeRegisterJson).jsonObject
        val address = account.getValue("deliveryAddress").jsonObject
        val billingAddress = JsonObject(address + ("company" to JsonPrimitive(company)))
        val billingAddressField = if (sameAsDelivery) "deliveryAddress" else "invoiceAddress"
        return JsonObject(
            account + mapOf(
                "customerType" to JsonPrimitive("business"),
                "sameAsDeliveryAddress" to JsonPrimitive(sameAsDelivery),
                billingAddressField to billingAddress
            )
        ).toString()
    }

    @Test
    fun `returns bad request when email is missing`() {
        val userRepository = InMemoryUserRepository()
        val handler = RegisterHandler(
            UserManager(userRepository, clock = clock),
            AuthManager(userRepository, InMemoryAuthTokenRepository(), clock = clock)
        )

        val response = handler.handle(
            HttpRequest(
                method = "POST",
                path = "/register",
                body = """{"password":"password-123"}"""
            )
        )

        assertEquals(400, response.statusCode)
    }

    @Test
    fun `returns bad request when any required registration field is missing`() {
        val requiredFields = listOf(
            "firstName",
            "lastName",
            "email",
            "password",
            "phone",
            "customerType",
            "deliveryAddress",
            "deliveryAddress.addressLine1",
            "deliveryAddress.townOrCity",
            "deliveryAddress.postcode",
            "deliveryAddress.country"
        )

        requiredFields.forEach { missingField ->
            val userRepository = InMemoryUserRepository()
            val handler = RegisterHandler(
                UserManager(userRepository, clock = clock),
                AuthManager(userRepository, InMemoryAuthTokenRepository(), clock = clock)
            )
            val response = handler.handle(
                HttpRequest(
                    method = "POST",
                    path = "/register",
                    body = registerJsonWithout(missingField)
                )
            )

            assertEquals(400, response.statusCode, "Expected missing $missingField to fail")
        }
    }

    private fun registerJsonWithout(field: String): String {
        val fields = mutableListOf(
            """"firstName": "Jane"""",
            """"lastName": "Smith"""",
            """"email": "buyer@example.com"""",
            """"password": "password-123"""",
            """"phone": "+351 912 345 678"""",
            """"customerType": "private_customer""""
        )
        val addressFields = mutableListOf(
            """"addressLine1": "Street and house number"""",
            """"townOrCity": "Lisbon"""",
            """"postcode": "1000-001"""",
            """"country": "Portugal""""
        )

        fields.removeIf { it.startsWith(""""$field"""") }
        if (field.startsWith("deliveryAddress.")) {
            val addressField = field.substringAfter(".")
            addressFields.removeIf { it.startsWith(""""$addressField"""") }
        }
        if (field != "deliveryAddress") {
            fields.add(""""deliveryAddress": { ${addressFields.joinToString(", ")} }""")
        }

        return "{ ${fields.joinToString(", ")} }"
    }
}

