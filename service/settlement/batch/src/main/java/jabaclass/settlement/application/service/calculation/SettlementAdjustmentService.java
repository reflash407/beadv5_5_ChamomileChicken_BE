package jabaclass.settlement.application.service.calculation;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import jabaclass.settlement.application.dto.calculation.SettlementCalculationRunPlan;
import jabaclass.settlement.application.exception.SettlementBatchErrorCode;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import jabaclass.settlement.domain.repository.SettlementAdjustmentRepository.Balance;
import jabaclass.settlement.domain.repository.SettlementAdjustmentRepository.Change;
import jabaclass.settlement.domain.repository.SettlementAdjustmentRepository;
import jabaclass.settlement.domain.repository.SettlementAggregationRepository;
import jabaclass.settlement.domain.repository.SettlementCalculationRepository;
import jabaclass.settlement.domain.repository.SettlementFeeStatementRepository;
import jabaclass.settlement.domain.repository.SettlementMonthlyPreparationRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SettlementAdjustmentService {

	private final SettlementCalculationChunk calculation;
	private final SettlementCalculationRepository calculations;
	private final SettlementMonthlyPreparationRepository preparation;
	private final SettlementAdjustmentRepository adjustments;
	private final SettlementAggregationRepository aggregation;
	private final SettlementFeeStatementRepository feeStatements;

	public SettlementCalculationChunk.Result calculateAndApply(
		SettlementCalculationRunPlan plan,
		List<SettlementCalculationInput> inputs
	) {
		SettlementCalculationChunk.Result result = calculation.calculate(inputs);
		if (result.calculations().isEmpty()) {
			return result;
		}

		Map<UUID, List<SettlementTargetCalculation>> bySeller = result.calculations().stream()
			.collect(Collectors.groupingBy(SettlementTargetCalculation::getSellerId));
		Map<UUID, Balance> balances = prepareBalances(plan.month(), bySeller.keySet());
		List<Change> changes = new ArrayList<>(balances.size());

		for (Balance balance : balances.values()) {
			SettlementAggregationTotals before = balance.totals();
			SettlementAggregationTotals after = addDelta(before, bySeller.get(balance.sellerId()));
			changes.add(new Change(before, after, balance.status() == SettlementStatus.PREPARING));
		}
		calculations.insertCalculations(result.calculations(), plan.id());
		applyChanges(plan.month(), changes, true, SettlementStatus.PREPARING);
		applyChanges(plan.month(), changes, false, SettlementStatus.CREATED);
		feeStatements.addFromCalculations(result.calculations().stream()
			.map(SettlementTargetCalculation::getId)
			.toList());
		adjustments.appendHistory(plan.id(), changes);

		return result;
	}

	private Map<UUID, Balance> prepareBalances(String month, Set<UUID> sellers) {
		Map<UUID, Balance> balances = new HashMap<>();
		Set<UUID> existingIds = new HashSet<>();
		for (Balance balance : adjustments.lockBalances(month, sellers)) {
			if (balance.status() != SettlementStatus.CREATED || balance.payoutStarted()) {
				throw rejected("송금이 시작됐거나 변경할 수 없는 정산입니다. settlementId=" + balance.totals().settlementId());
			}
			balances.put(balance.sellerId(), balance);
			existingIds.add(balance.totals().settlementId());
		}
		if (adjustments.hasPayoutOrOffset(existingIds)) {
			throw rejected("송금 시도 또는 상계가 기록된 정산은 변경할 수 없습니다.");
		}

		List<Settlement> missing = sellers.stream()
			.filter(seller -> !balances.containsKey(seller))
			.sorted()
			.map(seller -> Settlement.prepare(seller, month))
			.toList();
		preparation.insertPreparingSettlements(missing);
		for (Settlement settlement : missing) {
			SettlementAggregationTotals totals = new SettlementAggregationTotals(
				settlement.getId(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0);
			balances.put(settlement.getSellerId(), new Balance(settlement.getSellerId(), totals, SettlementStatus.PREPARING, false));
		}
		return balances;
	}

	private SettlementAggregationTotals addDelta(
		SettlementAggregationTotals before,
		List<SettlementTargetCalculation> rows
	) {
		BigDecimal gross = before.gross();
		BigDecimal fee = before.fee();
		BigDecimal net = before.net();
		for (SettlementTargetCalculation row : rows) {
			row.linkToSettlement(before.settlementId());
			gross = gross.add(row.getSettlementBaseAmount());
			fee = fee.add(row.getFeeAmount());
			net = net.add(row.getNetAmount());
		}
		return new SettlementAggregationTotals(before.settlementId(), gross, fee, net, before.count() + rows.size());
	}

	private void applyChanges(String month, List<Change> changes, boolean newSettlement, SettlementStatus expected) {
		List<SettlementAggregationTotals> totals = changes.stream()
			.filter(change -> change.newSettlement() == newSettlement)
			.map(Change::after)
			.toList();
		if (aggregation.finalizeSettlements(month, totals, expected, SettlementStatus.CREATED) != totals.size()) {
			throw rejected("누락분 반영 전에 월 정산 상태가 변경됐습니다.");
		}
	}

	private BusinessException rejected(String detail) {
		return new BusinessException(SettlementBatchErrorCode.SETTLEMENT_CALCULATION_CHANGE_REJECTED, detail);
	}
}
