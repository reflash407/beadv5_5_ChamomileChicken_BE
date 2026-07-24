package jabaclass.settlement.infrastructure.batch.partition;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationPartitioner.Plan;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationRange.Boundary;
import jabaclass.settlement.infrastructure.batch.partition.SettlementHourlyPlanningQueries.HourCount;
import jabaclass.settlement.infrastructure.batch.partition.SettlementHourlyPartitionBoundarySelector.Selection;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;

class SettlementHourlyCalculationPartitionPlanner implements SettlementCalculationPartitionPlanner {

	private static final Logger log = LoggerFactory.getLogger(SettlementHourlyCalculationPartitionPlanner.class);

	private final SettlementHourlyPlanningQueries candidates;
	private final SettlementHourlyPartitionBoundarySelector boundarySelector;

	SettlementHourlyCalculationPartitionPlanner(
		SettlementHourlyPlanningQueries candidates,
		SettlementHourlyPartitionBoundarySelector boundarySelector
	) {
		this.candidates = candidates;
		this.boundarySelector = boundarySelector;
	}

	@Override
	public Plan plan(SettlementCalculationWindow window, SettlementTargetType type, long rowsPerPartition) {
		List<HourCount> hours = candidates.countByHour(window, type);
		Selection selection = boundarySelector.select(hours, rowsPerPartition);
		if (!selection.positionsByHour().isEmpty()) {
			logDecision(type, selection, "rank-within-hour");
			return new Plan(selection.candidateCount(), findExactBoundaries(window, type, selection.positionsByHour()));
		}
		logDecision(type, selection, selection.hourStarts().isEmpty() ? "single" : "hourly");
		return new Plan(selection.candidateCount(), selection.hourStarts());
	}

	private void logDecision(SettlementTargetType type, Selection selection, String mode) {
		log.info("Settlement calculation boundary selection. type={} mode={} reason={} largestEstimatedRows={}",
			type, mode, selection.reason(), selection.largestEstimatedRows());
	}

	private List<Boundary> findExactBoundaries(
		SettlementCalculationWindow window,
		SettlementTargetType type,
		Map<LocalDateTime, List<Long>> positionsByHour
	) {
		List<Boundary> boundaries = new ArrayList<>();
		for (Map.Entry<LocalDateTime, List<Long>> entry : positionsByHour.entrySet()) {
			List<Long> positions = entry.getValue();
			List<Boundary> found = candidates.findBoundariesWithinHour(window, type, entry.getKey(), positions);
			if (found.size() != positions.size()) {
				throw new IllegalStateException("Settlement %s partition boundaries at %s: expected %d, found %d"
					.formatted(type, entry.getKey(), positions.size(), found.size()));
			}
			boundaries.addAll(found);
		}
		return boundaries;
	}
}
