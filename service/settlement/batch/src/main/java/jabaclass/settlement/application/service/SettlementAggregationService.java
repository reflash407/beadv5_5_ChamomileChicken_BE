package jabaclass.settlement.application.service;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.application.dto.SettlementAggregationResult;
import jabaclass.settlement.application.usecase.SettlementAggregationUseCase;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.SettlementAggregationRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SettlementAggregationService implements SettlementAggregationUseCase {

	private final SettlementAggregationRepository repository;

	@Override
	@Transactional
	public SettlementAggregationResult aggregate(String month, List<UUID> settlementIds) {
		Set<UUID> ids = Set.copyOf(settlementIds);
		List<SettlementAggregationTotals> totals = repository.sumCalculations(ids);
		int finalized = finalizeSettlements(month, totals);
		return new SettlementAggregationResult(finalized, ids.size() - finalized);
	}

	@Override
	@Transactional
	public int finalizeSettlements(String month, List<? extends SettlementAggregationTotals> totals) {
		return repository.finalizeSettlements(month, totals, SettlementStatus.PREPARING, SettlementStatus.CREATED);
	}
}
