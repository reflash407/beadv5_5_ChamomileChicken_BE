package jabaclass.settlement.application.service.calculation;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.springframework.stereotype.Service;

import jabaclass.settlement.application.dto.calculation.OriginalPaymentCalculation;
import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import jabaclass.settlement.application.exception.SettlementCalculationErrorCode;
import jabaclass.settlement.application.exception.SettlementCalculationHoldException;
import jabaclass.settlement.application.exception.SettlementCalculationInvalidException;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;

@Service
public class SettlementRefundCalculationService {

	public SettlementTargetCalculation calculate(
		SettlementCalculationInput input,
		OriginalPaymentCalculation original
	) {
		if (input.paymentId() == null || input.refundId() == null || input.orderCancellationId() == null) {
			throw new SettlementCalculationHoldException(SettlementCalculationErrorCode.REFUND_TRACKING_ID_MISSING);
		}

		if (original == null) {
			throw new SettlementCalculationHoldException(SettlementCalculationErrorCode.ORIGINAL_PAYMENT_MISSING);
		}

		SettlementTargetCalculation payment = original.calculation();
		validateRefund(input, original);

		BigDecimal fee = calculateReversedFee(input.amount().abs(), payment);

		return SettlementTargetCalculation.calculatedRefund(
			input.id(),
			input.month(),
			input.sellerId(),
			input.amount(),
			payment,
			fee
		);
	}

	private void validateRefund(SettlementCalculationInput input, OriginalPaymentCalculation original) {
		SettlementTargetCalculation payment = original.calculation();
		BigDecimal amount = payment.getSettlementBaseAmount();
		BigDecimal fee = payment.getFeeAmount();
		BigDecimal net = payment.getNetAmount();

		// 주문당 전체 수량 취소 한 번을 지원한다.
		boolean matchingTarget = original.orderId().equals(input.orderId())
			&& original.paymentId().equals(input.paymentId())
			&& payment.getSellerId().equals(input.sellerId())
			&& original.productId().equals(input.productId())
			&& input.quantity() > 0
			&& input.quantity() == original.quantity();

		boolean validAmounts = input.amount().signum() <= 0
			&& amount.signum() >= 0
			&& input.amount().abs().compareTo(amount) <= 0
			&& fee != null
			&& net != null
			&& fee.signum() >= 0
			&& fee.compareTo(amount) <= 0
			&& amount.subtract(fee).compareTo(net) == 0;

		if (!matchingTarget || !validAmounts) {
			throw new SettlementCalculationHoldException(SettlementCalculationErrorCode.REFUND_ORIGINAL_MISMATCH);
		}
		if (input.occurredAt().isBefore(original.occurredAt())) {
			throw new SettlementCalculationInvalidException(SettlementCalculationErrorCode.REFUND_BEFORE_PAYMENT);
		}
	}

	private BigDecimal calculateReversedFee(BigDecimal reversal, SettlementTargetCalculation payment) {
		BigDecimal amount = payment.getSettlementBaseAmount();
		BigDecimal fee = payment.getFeeAmount();

		// 전액 환불은 원결제의 절사 잔액까지 그대로 환입한다.
		if (reversal.compareTo(amount) == 0) {
			return fee.negate();
		}

		return fee.multiply(reversal)
			.divide(amount, 2, RoundingMode.DOWN)
			.negate();
	}
}
