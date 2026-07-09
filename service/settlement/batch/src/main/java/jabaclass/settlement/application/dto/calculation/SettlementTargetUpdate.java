package jabaclass.settlement.application.dto.calculation;

import java.util.UUID;

import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculationStatus;

public record SettlementTargetUpdate(
	UUID id,
	SettlementTargetCalculationStatus status,
	String reason
) {

	public static SettlementTargetUpdate calculated(UUID id) {
		return new SettlementTargetUpdate(id, SettlementTargetCalculationStatus.CALCULATED, null);
	}

	public static SettlementTargetUpdate onHold(UUID id, String reason) {
		return new SettlementTargetUpdate(id, SettlementTargetCalculationStatus.ON_HOLD, reason);
	}

	public static SettlementTargetUpdate invalid(UUID id, String reason) {
		return new SettlementTargetUpdate(id, SettlementTargetCalculationStatus.INVALID, reason);
	}
}
