package jabaclass.settlement.domain.model;

import java.math.BigDecimal;
import java.util.UUID;

public record SettlementCalculationForAggregation(
	UUID settlementId,
	BigDecimal gross,
	BigDecimal fee,
	BigDecimal net,
	BigDecimal appliedFeeRate
) {
}
