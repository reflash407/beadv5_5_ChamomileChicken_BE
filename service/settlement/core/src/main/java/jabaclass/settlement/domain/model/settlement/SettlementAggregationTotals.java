package jabaclass.settlement.domain.model.settlement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;

public record SettlementAggregationTotals(
	UUID settlementId,
	BigDecimal gross,
	BigDecimal fee,
	BigDecimal net,
	long count,
	List<SettlementFeeLine> feeLines
) {

	public SettlementAggregationTotals {
		feeLines = List.copyOf(feeLines);
	}

	public SettlementAggregationTotals(UUID id, BigDecimal gross, BigDecimal fee, BigDecimal net, long count) {
		this(id, gross, fee, net, count, List.of());
	}

	public SettlementAggregationTotals withFeeLines(List<SettlementFeeLine> lines) {
		BigDecimal lineGross = BigDecimal.ZERO;
		BigDecimal lineFee = BigDecimal.ZERO;
		long lineCount = 0;
		for (SettlementFeeLine line : lines) {
			lineGross = lineGross.add(line.base());
			lineFee = lineFee.add(line.fee());
			lineCount = Math.addExact(lineCount, line.count());
		}
		if (lineGross.compareTo(gross) != 0 || lineFee.compareTo(fee) != 0 || lineCount != count) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_AGGREGATION_MISMATCH,
				"요율별 명세와 월 정산 합계가 일치하지 않습니다. settlementId=" + settlementId);
		}
		return new SettlementAggregationTotals(settlementId, gross, fee, net, count, lines);
	}

	public BigDecimal effectiveRate() {
		return gross.signum() == 0 ? BigDecimal.ZERO : fee.divide(gross, 4, RoundingMode.DOWN);
	}
}
