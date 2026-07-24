package jabaclass.settlement.infrastructure.batch.partition;

import static jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationPartitionPlanner.boundaryPositions;

import java.util.List;

import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationPartitioner.Plan;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationRange.Boundary;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;
import jabaclass.settlement.infrastructure.persistence.SettlementCalculationPartitionRepository;

public class SettlementExactCalculationPartitionPlanner implements SettlementCalculationPartitionPlanner {

	private final SettlementCalculationPartitionRepository candidates;

	public SettlementExactCalculationPartitionPlanner(SettlementCalculationPartitionRepository candidates) {
		this.candidates = candidates;
	}

	@Override
	public Plan plan(SettlementCalculationWindow window, SettlementTargetType type, long rowsPerPartition) {
		long count = candidates.count(window, type);
		List<Long> positions = boundaryPositions(count, rowsPerPartition);
		if (positions.isEmpty()) {
			return new Plan(count, List.of());
		}

		List<Boundary> boundaries = candidates.findBoundaries(window, type, positions);
		if (boundaries.size() != positions.size()) {
			throw new IllegalStateException("Settlement %s partition boundaries: expected %d, found %d"
				.formatted(type, positions.size(), boundaries.size()));
		}
		return new Plan(count, boundaries);
	}
}
