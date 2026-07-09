package jabaclass.settlement.domain.model.settlement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

/** 정산 ID로 연결된 계산 상세의 부호 있는 합계. */
public record SettlementAggregationTotals(
	UUID settlementId,
	BigDecimal gross,
	BigDecimal fee,
	BigDecimal net,
	long count
) {

	public BigDecimal effectiveRate() {
		return gross.signum() == 0 ? BigDecimal.ZERO : fee.divide(gross, 4, RoundingMode.DOWN);
	}
}
