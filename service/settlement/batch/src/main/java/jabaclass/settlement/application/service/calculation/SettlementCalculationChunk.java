package jabaclass.settlement.application.service.calculation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.application.exception.SettlementBatchErrorCode;
import jabaclass.settlement.application.dto.calculation.OriginalPaymentCalculation;
import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import jabaclass.settlement.application.dto.calculation.SettlementPaymentPolicySelection;
import jabaclass.settlement.application.dto.calculation.SettlementTargetUpdate;
import jabaclass.settlement.application.exception.SettlementCalculationHoldException;
import jabaclass.settlement.application.exception.SettlementCalculationInvalidException;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.domain.repository.SettlementCalculationQueryRepository;
import jabaclass.settlement.domain.repository.SettlementMonthlyPreparationRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SettlementCalculationChunk {

	private final SettlementCalculationQueryRepository calculationQueryRepository;
	private final SettlementMonthlyPreparationRepository preparationRepository;
	private final SettlementPaymentPolicyService paymentPolicyService;
	private final SettlementPaymentCalculationService paymentCalculationService;
	private final SettlementRefundCalculationService refundCalculationService;

	public Result calculate(String settlementMonth, List<? extends SettlementCalculationInput> items) {
		Result result = calculate(items);
		linkToPreparedSettlements(settlementMonth, result.calculations());
		return result;
	}

	public Result calculate(List<? extends SettlementCalculationInput> items) {
		List<? extends SettlementCalculationInput> payments = items.stream()
			.filter(item -> item.type() == SettlementTargetType.PAYMENT)
			.toList();
		SettlementPaymentPolicySelection selection = paymentPolicyService.selectPolicies(payments);
		Map<UUID, OriginalPaymentCalculation> originals = findOriginalPayments(items);

		List<SettlementTargetCalculation> calculations = new ArrayList<>();
		List<SettlementTargetUpdate> failures = new ArrayList<>();

		for (SettlementCalculationInput item : items) {
			String holdReason = selection.holdReasons().get(item.id());
			if (holdReason != null) {
				failures.add(SettlementTargetUpdate.onHold(item.id(), holdReason));
				continue;
			}

			try {
				SettlementTargetCalculation calculation = item.type() == SettlementTargetType.PAYMENT
					? paymentCalculationService.calculate(item, selection.policies().get(item.id()))
					: refundCalculationService.calculate(item, originals.get(item.paymentId()));
				calculations.add(calculation);
			} catch (SettlementCalculationHoldException hold) {
				failures.add(SettlementTargetUpdate.onHold(item.id(), hold.getMessage()));
			} catch (SettlementCalculationInvalidException invalid) {
				failures.add(SettlementTargetUpdate.invalid(item.id(), invalid.getMessage()));
			}
		}

		return new Result(calculations, failures);
	}

	private void linkToPreparedSettlements(String month, List<SettlementTargetCalculation> calculations) {
		if (calculations.isEmpty()) {
			return;
		}

		Set<UUID> sellerIds = calculations.stream()
			.map(SettlementTargetCalculation::getSellerId)
			.collect(Collectors.toSet());
		Map<UUID, UUID> settlementIds = preparationRepository.findPreparingIdsBySeller(month, sellerIds);
		for (SettlementTargetCalculation calculation : calculations) {
			UUID settlementId = settlementIds.get(calculation.getSellerId());
			if (settlementId == null) {
				throw new BusinessException(
					SettlementBatchErrorCode.SETTLEMENT_PREPARATION_MISSING,
					"month=" + month + ", sellerId=" + calculation.getSellerId()
				);
			}
			calculation.linkToSettlement(settlementId);
		}
	}

	private Map<UUID, OriginalPaymentCalculation> findOriginalPayments(
		List<? extends SettlementCalculationInput> items
	) {
		Set<UUID> paymentIds = items.stream()
			.filter(item -> item.type() == SettlementTargetType.REFUND)
			.map(SettlementCalculationInput::paymentId)
			.filter(Objects::nonNull)
			.collect(Collectors.toSet());

		return calculationQueryRepository.findOriginalPayments(paymentIds);
	}

	public record Result(List<SettlementTargetCalculation> calculations, List<SettlementTargetUpdate> failures) {
	}
}
