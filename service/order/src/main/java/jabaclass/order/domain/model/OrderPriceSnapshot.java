package jabaclass.order.domain.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public record OrderPriceSnapshot(
	UUID productId,
	UUID sellerId,
	UUID scheduleId,
	String productName,
	LocalDateTime classStartAt,
	int quantity,
	BigDecimal unitPrice,
	BigDecimal originalAmount,
	BigDecimal sellerDiscountAmount,
	BigDecimal platformDiscountAmount,
	BigDecimal sellerGrossAmount,
	BigDecimal customerPayableAmount
) {
}
