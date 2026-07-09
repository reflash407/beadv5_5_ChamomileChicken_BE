package jabaclass.settlement.application.service.calculation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.application.exception.SettlementBatchErrorCode;
import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import jabaclass.settlement.application.dto.calculation.SettlementTargetUpdate;
import jabaclass.settlement.application.usecase.SettlementCalculationUseCase;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import jabaclass.settlement.domain.repository.SettlementCalculationQueryRepository;
import jabaclass.settlement.domain.repository.SettlementCalculationRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SettlementCalculateService implements SettlementCalculationUseCase {

	private final SettlementCalculationQueryRepository calculationQueryRepository;
	private final SettlementCalculationRepository calculationRepository;
	private final SettlementCalculationChunk chunkCalculation;

	@Override
	@Transactional
	public void calculate(String settlementMonth, List<? extends SettlementCalculationInput> items) {
		if (items.isEmpty()) {
			return;
		}

		Set<UUID> targetIds = items.stream()
			.map(SettlementCalculationInput::id)
			.collect(Collectors.toSet());

		Map<UUID, SettlementTargetCalculation> existing = calculationQueryRepository
			.findExistingCalculations(targetIds);
		List<SettlementCalculationInput> uncalculated = new ArrayList<>(items.size());
		for (SettlementCalculationInput item : items) {
			SettlementTargetCalculation previous = existing.get(item.id());
			if (previous == null) {
				uncalculated.add(item);
			} else {
				validateExisting(item, previous);
			}
		}

		SettlementCalculationChunk.Result result = chunkCalculation.calculate(settlementMonth, uncalculated);
		Map<UUID, SettlementTargetUpdate> failures = result.failures().stream()
			.collect(Collectors.toMap(SettlementTargetUpdate::id, update -> update, (first, last) -> last));
		List<SettlementTargetUpdate> updates = new ArrayList<>(items.size());
		for (SettlementCalculationInput item : items) {
			SettlementTargetUpdate failure = failures.get(item.id());
			updates.add(failure == null ? SettlementTargetUpdate.calculated(item.id()) : failure);
		}

		// 계산 결과와 타겟 상태는 청크 트랜잭션에서 함께 저장한다.
		calculationRepository.insertCalculations(result.calculations());
		calculationRepository.updateTargets(updates);
	}

	private void validateExisting(SettlementCalculationInput input, SettlementTargetCalculation existing) {
		if (!existing.getSellerId().equals(input.sellerId())
			|| !existing.getSettlementMonth().equals(input.month())
			|| existing.getSettlementBaseAmount().compareTo(input.amount()) != 0
			|| existing.getFeeAmount() == null
			|| existing.getNetAmount() == null
			|| input.amount().subtract(existing.getFeeAmount()).compareTo(existing.getNetAmount()) != 0) {
			throw new BusinessException(SettlementBatchErrorCode.SETTLEMENT_CALCULATION_MISMATCH, "targetId=" + input.id());
		}
	}
}
