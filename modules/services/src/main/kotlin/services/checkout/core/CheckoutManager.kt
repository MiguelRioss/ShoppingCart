package services.checkout.core

import PaymentProviderResolver
import domain.checkout.payment.CheckoutPaymentRequest
import domain.checkout.CheckoutSession
import domain.checkout.toCheckoutLineItem
import domain.checkout.CreateCheckoutSessionRequest
import domain.checkout.toShipmentDestination
import domain.client.BusinessClient
import domain.client.VatVerificationStatus
import services.cart.PurchasableProductReader
import services.cart.ShoppingCartService
import services.checkout.payment.core.PaymentProviderInterface
import services.common.ServiceErrorCode
import services.common.ServiceException
import services.shipping.rates.ShippingChargeProvider
import services.order.OrderService
import services.tax.VatVerifier
import services.tax.ViesVatVerifier

/**
 * Creates checkout sessions for saved shopping carts.
 *
 * The manager resolves cart products into payment line items and appends an
 * optional carrier-neutral shipping line item when the caller supplies one.
 */
class CheckoutManager(
    private val shoppingCartService: ShoppingCartService,
    private val paymentProviderResolver: PaymentProviderResolver,
    private val shippingChargeProvider: ShippingChargeProvider? = null,
    purchasableProductReader: PurchasableProductReader,
    private val orderService: OrderService = services.order.OrderManager(db.offline.InMemoryOrderRepository()),
    private val vatVerifier: VatVerifier? = null
) : CheckoutService {

    private val validator =
        CheckoutValidator()

    private val checkoutProductResolver =
        CheckoutProductResolver(
            purchasableProductReader
        )

    override fun createCheckoutSession(
        request: CreateCheckoutSessionRequest
    ): CheckoutSession {
        val cart =
            shoppingCartService.getCartBySessionId(
                request.sessionId
            )
                ?: throw ServiceException(
                    errorCode =
                        ServiceErrorCode.CartNotFound,
                    description =
                        "No shopping cart exists for sessionId ${request.sessionId}"
                )

        require(cart.userId == null || cart.userId == request.client?.contact?.userId) {
            "This shopping cart belongs to another user"
        }

        validator.validateCart(
            cart
        )
        val productLineItems =
            cart.products.map(
                checkoutProductResolver::resolve
            )

        require(
            request.shippingCharge != null ||
                    request.deliveryAddress != null
        ) {
            "deliveryAddress is required when shippingCharge is not supplied"
        }

        val shippingCharge =
            request.shippingCharge
                ?: requireNotNull(shippingChargeProvider) {
                    "shippingChargeProvider is required when shippingCharge is not supplied"
                }.calculateShipping(
                    cart = cart,
                    destination = request.toShipmentDestination()
                )

        val shippingLineItem =
            shippingCharge?.toCheckoutLineItem()
        val lineItems =
            productLineItems +
                    listOfNotNull(
                        shippingLineItem
                    )


        val destinationCountry = request.deliveryAddress?.toShipmentAddress()?.countryCode
        val vatVerification = if (ViesVatVerifier.isOtherEuDestination(destinationCountry)) {
            (request.client as? BusinessClient)?.vatNumber?.let { vatVerifier?.verify(it) }
        } else {
            null
        }
        val vatPrefix = if (destinationCountry == "GR") "EL" else destinationCountry
        val euVatNumber = vatVerification
            ?.takeIf { it.status == VatVerificationStatus.VALID && vatPrefix != null && it.number.startsWith(vatPrefix) }
            ?.takeIf { shippingCharge?.originCountries == setOf("PT") }
            ?.number

        val paymentRequest =
            CheckoutPaymentRequest(
                cartId = cart.id.toString(),
                sessionId = request.sessionId,
                successUrl = request.successUrl,
                cancelUrl = request.cancelUrl,
                destinationCountry = destinationCountry,
                deliveryAddress = request.deliveryAddress,
                lineItems = lineItems,
                client = request.client,
                euVatNumber = euVatNumber
            )

        val paymentProvider = paymentProviderResolver.resolve(
            originCountry = "PT",
            destinationCountry = requireNotNull(
                request.deliveryAddress?.country
            ) {
                "Delivery country is required to select the Stripe account"
            }
        )

        val checkout = paymentProvider.createCheckoutSession(
            paymentRequest
        )

        orderService.createForCheckout(
            checkout.id,
            request.copy(vatVerification = vatVerification),
            cart,
            productLineItems,
            shippingCharge
        )
        return checkout
    }


}
