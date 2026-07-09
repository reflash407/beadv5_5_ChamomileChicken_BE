package jabaclass.settlement.application.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public record SettlementRefundSource(
	UUID eventId,
	UUID orderId,
	UUID paymentId,
	UUID refundId,
	UUID sellerId,
	UUID productId,
	BigDecimal settlementBaseAmount,
	LocalDateTime occurredAt,
	UUID orderCancellationId,
	String sourceOperationId,
	int quantity) {
}
