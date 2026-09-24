package jabaclass.settlement.presentation.dto.response;

import java.math.BigDecimal;

import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;
import jabaclass.settlement.domain.model.settlement.SettlementFeeStatement;

public record SellerFeeStatementResponse(
	BigDecimal appliedFeeRate,
	BigDecimal settlementBaseAmount,
	BigDecimal feeAmount,
	long transactionCount
) {

	public static SellerFeeStatementResponse from(SettlementFeeStatement statement) {
		return new SellerFeeStatementResponse(
			SettlementFeeLine.appliedRate(statement.getRateMicros()),
			statement.getBaseAmount(),
			statement.getFeeAmount(),
			statement.getTransactionCount()
		);
	}

	public static SellerFeeStatementResponse from(SettlementFeeLine line) {
		return new SellerFeeStatementResponse(
			SettlementFeeLine.appliedRate(line.rateMicros()), line.base(), line.fee(), line.count()
		);
	}
}
