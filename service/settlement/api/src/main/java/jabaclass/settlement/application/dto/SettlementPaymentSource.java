package jabaclass.settlement.application.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public record SettlementPaymentSource(
	UUID eventId,
	UUID orderId,
	UUID paymentId,
	UUID sellerId,
	UUID productId,
	BigDecimal settlementBaseAmount,
	LocalDateTime occurredAt,
	String sourceOperationId,
	BigDecimal originalAmount,
	BigDecimal sellerDiscountAmount,
	BigDecimal platformDiscountAmount,
	int quantity) {
}
