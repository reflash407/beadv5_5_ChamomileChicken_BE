package jabaclass.settlement.domain.repository;

import java.util.Optional;
import java.util.UUID;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationRunPlan;

public interface SettlementCalculationRunRepository {

	Optional<SettlementCalculationRunPlan> find(UUID id);

	Optional<SettlementCalculationRunPlan> latestDaily();

	boolean hasUnfinished(String month, UUID runId, boolean globalDaily);

	boolean hasUnfinished(String month);

	void insert(SettlementCalculationRunPlan plan);

	void complete(UUID id);

	boolean hasSettlementsWithPreparationState(String month, boolean preparing);

	boolean hasOutsideRefund(UUID runId);

	void resetResults(UUID runId);
}
