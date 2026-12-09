package domain.client

import domain.user.User
import domain.checkout.CheckoutDeliveryAddress
import domain.checkout.toCheckoutDeliveryAddress
import dto.auth.CustomerType
import java.util.UUID

sealed interface Client {
    val contact: ClientContact
}

data class PrivateClient(override val contact: ClientContact) : Client

data class BusinessClient(
    override val contact: ClientContact,
    val companyName: String?,
    val vatNumber: String?,
    val billingAddress: CheckoutDeliveryAddress? = null
) : Client

data class ClientContact(
    val userId: UUID? = null,
    val email: String? = null,
    val firstName: String? = null,
    val lastName: String? = null,
    val phone: String? = null
) {
    val fullName: String?
        get() = listOfNotNull(firstName, lastName).joinToString(" ").takeIf(String::isNotBlank)
}

fun User.toClient(): Client {
    val contact = ClientContact(id, email, firstName, lastName, phone)
    return when (CustomerType.from(customerType)) {
        CustomerType.Business -> BusinessClient(
            contact = contact,
            companyName = (if (sameAsDeliveryAddress) deliveryCompany else invoiceCompany)
                ?.trim()?.takeIf(String::isNotEmpty),
            vatNumber = vatNumber?.trim()?.takeIf(String::isNotEmpty),
            billingAddress = if (sameAsDeliveryAddress) toCheckoutDeliveryAddress() else CheckoutDeliveryAddress(
                company = invoiceCompany,
                addressLine1 = invoiceAddressLine1,
                addressLine2 = invoiceAddressLine2,
                townOrCity = invoiceTownOrCity,
                postcode = invoicePostcode,
                country = invoiceCountry
            )
        )
        CustomerType.PrivateCustomer, null -> PrivateClient(contact)
    }
}
