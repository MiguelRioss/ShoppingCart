package services.checkout.core

import domain.cart.ShoppingCart
import domain.checkout.CheckoutDeliveryAddress
import domain.checkout.CheckoutLineItem
import domain.checkout.CheckoutShippingCharge
import domain.checkout.CreateCheckoutSessionRequest
import domain.checkout.toCheckoutLineItem
import domain.client.BusinessClient
import domain.order.*
import java.math.BigDecimal

/** Captures the account, cart and amounts as they were at checkout. */
fun orderSnapshot(
    request: CreateCheckoutSessionRequest,
    cart: ShoppingCart,
    productLineItems: List<CheckoutLineItem>,
    shippingCharge: CheckoutShippingCharge?
): OrderSnapshot {
    require(productLineItems.isNotEmpty()) { "Cannot create an order snapshot without products" }
    val shippingLine = shippingCharge?.toCheckoutLineItem()
    val items = productLineItems + listOfNotNull(shippingLine)
    val currency = productLineItems.first().currency.lowercase()
    require(items.all { it.currency.lowercase() == currency }) { "All checkout items must use the same currency" }
    require(items.all { it.quantity > 0 }) { "Checkout item quantities must be positive" }

    val subtotal = productLineItems.sumOf { it.amountTotal }
    val shippingTotal = shippingLine?.amountTotal ?: BigDecimal.ZERO
    val contact = request.client?.contact
    val business = request.client as? BusinessClient
    return OrderSnapshot(
        cartId = cart.id.toString(),
        cartUpdatedAt = cart.dateTime.toString(),
        userId = contact?.userId?.toString(),
        customerEmail = contact?.email,
        customerFirstName = contact?.firstName,
        customerLastName = contact?.lastName,
        customerPhone = contact?.phone?.takeIf(String::isNotBlank),
        billingCustomer = business?.let {
            OrderBillingCustomer(it.companyName, it.vatNumber, it.billingAddress?.toOrderAddress())
        },
        vatVerification = request.vatVerification?.let {
            OrderVatVerification(it.number, it.status.name, it.checkedAt.toString())
        },
        currency = currency,
        productSubtotal = subtotal,
        shippingTotal = shippingTotal,
        total = subtotal + shippingTotal,
        items = items.map {
            OrderItem(it.productId, it.name, it.quantity, it.amountTotal, it.currency,
                it.description, it.imageUrl, it.generalLeadTime)
        },
        shipping = shippingCharge?.let {
            OrderShipping(
                shippingTotal, requireNotNull(shippingLine).currency, it.serviceType, it.serviceName, it.estimatedDeliveryDate,
                it.originalAmount, it.originalCurrency, it.originServiceTypes
            )
        },
        deliveryAddress = request.deliveryAddress?.toOrderAddress(),
        cartProducts = cart.products.map {
            OrderCartProduct(it.productId, it.isSample, it.totalPricePerProduct,
                it.squareMeters, it.amountBoxes, it.sampleUnits)
        },
        taxAmount = BigDecimal("0.00"),
        taxCurrency = "eur",
        taxCalculation = "temporary_zero",
        invoiceIssuerAccount = if (request.deliveryAddress?.country == "GB") "UK" else "PT"
    )
}

private fun CheckoutDeliveryAddress.toOrderAddress() =
    OrderAddress(company, addressLine1, addressLine2, townOrCity, postcode, country)
