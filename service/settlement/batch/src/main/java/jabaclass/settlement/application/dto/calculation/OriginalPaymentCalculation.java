package jabaclass.settlement.application.dto.calculation;

import java.time.LocalDateTime;
import java.util.UUID;

import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;

public record OriginalPaymentCalculation(
	SettlementTargetCalculation calculation,
	UUID orderId,
	UUID paymentId,
	UUID productId,
	LocalDateTime occurredAt,
	int quantity
) {
}
