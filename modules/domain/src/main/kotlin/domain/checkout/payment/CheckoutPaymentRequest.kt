package domain.checkout.payment

import domain.checkout.CheckoutLineItem
import domain.checkout.CheckoutDeliveryAddress
import domain.client.Client

/**
 * Payment-provider command for creating a checkout session.
 *
 * @property cartId shopping cart id used for provider metadata
 * @property sessionId application session id used for provider metadata
 * @property successUrl URL where the customer returns after successful payment
 * @property cancelUrl URL where the customer returns after canceling payment
 * @property client customer associated with the payment
 * @property lineItems product and optional shipping line items to charge
 */
data class CheckoutPaymentRequest(
    val cartId: String,
    val sessionId: String,
    val successUrl: String,
    val cancelUrl: String,
    val destinationCountry: String? = null,
    val deliveryAddress: CheckoutDeliveryAddress? = null,
    val lineItems: List<CheckoutLineItem>,
    val client: Client? = null,
    /** Validated EU VAT number selected for this shipment by checkout. */
    val euVatNumber: String? = null
)
