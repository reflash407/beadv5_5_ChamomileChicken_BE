package jabaclass.order.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.application.exception.OrderResourceRejectedException;

public record CheckoutAmounts(
	BigDecimal depositAmount,
	BigDecimal pgAmount,
	BigDecimal totalAmount,
	BigDecimal roundingAdjustmentAmount
) {
	public static CheckoutAmounts calculate(
		OrderPriceSnapshot price, UUID productId, UUID scheduleId, int quantity, BigDecimal depositAmount
	) {
		if (price == null || !productId.equals(price.productId()) || !scheduleId.equals(price.scheduleId())
			|| quantity != price.quantity() || price.sellerId() == null
			|| price.unitPrice() == null || price.originalAmount() == null
			|| price.sellerDiscountAmount() == null || price.platformDiscountAmount() == null
			|| price.sellerGrossAmount() == null || price.customerPayableAmount() == null
			|| price.unitPrice().signum() < 0 || price.sellerDiscountAmount().signum() < 0
			|| price.platformDiscountAmount().signum() < 0 || price.customerPayableAmount().signum() < 0
			|| price.unitPrice().multiply(BigDecimal.valueOf(quantity)).compareTo(price.originalAmount()) != 0
			|| price.originalAmount().subtract(price.sellerDiscountAmount()).compareTo(price.sellerGrossAmount()) != 0
			|| price.sellerGrossAmount().subtract(price.platformDiscountAmount())
				.compareTo(price.customerPayableAmount()) != 0) {
			throw new OrderResourceRejectedException(OrderErrorCode.ORDER_PRICE_SNAPSHOT_INVALID);
		}
		if (depositAmount.compareTo(price.customerPayableAmount()) > 0) {
			throw new OrderResourceRejectedException(OrderErrorCode.ORDER_DEPOSIT_AMOUNT_EXCEEDS_PRICE);
		}
		BigDecimal pgAmount = price.customerPayableAmount().subtract(depositAmount)
			.setScale(0, RoundingMode.DOWN).setScale(2);
		if (pgAmount.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) {
			throw new OrderResourceRejectedException(OrderErrorCode.ORDER_EXPECTED_PG_AMOUNT_INVALID);
		}
		BigDecimal totalAmount = pgAmount.add(depositAmount);
		return new CheckoutAmounts(
			depositAmount, pgAmount, totalAmount, price.customerPayableAmount().subtract(totalAmount)
		);
	}
}
