package jabaclass.settlement.application.service.calculation;

import java.math.BigDecimal;

import org.springframework.stereotype.Service;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import jabaclass.settlement.application.dto.calculation.SettlementPaymentPolicy;
import jabaclass.settlement.application.exception.SettlementCalculationErrorCode;
import jabaclass.settlement.application.exception.SettlementCalculationHoldException;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SettlementPaymentCalculationService {

	private final SettlementFeeCalculator settlementFeeCalculator;

	public SettlementTargetCalculation calculate(
		SettlementCalculationInput input,
		SettlementPaymentPolicy policy
	) {
		if (input.amount().signum() < 0 || input.quantity() <= 0) {
			throw new SettlementCalculationHoldException(SettlementCalculationErrorCode.PAYMENT_AMOUNT_OR_QUANTITY_INVALID);
		}

		BigDecimal fee = settlementFeeCalculator.calculateFeeAmount(input.amount(), policy.rate());

		return SettlementTargetCalculation.calculatedPayment(
			input.id(),
			input.month(),
			input.sellerId(),
			input.amount(),
			policy.grade(),
			policy.base(),
			policy.promotion(),
			policy.rate(),
			fee
		);
	}
}
