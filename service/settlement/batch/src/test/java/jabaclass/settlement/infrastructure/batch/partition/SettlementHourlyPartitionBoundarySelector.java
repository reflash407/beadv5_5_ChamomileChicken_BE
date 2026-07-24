package jabaclass.settlement.infrastructure.batch.partition;

import static jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationPartitionPlanner.boundaryPositions;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationRange.Boundary;
import jabaclass.settlement.infrastructure.batch.partition.SettlementHourlyPlanningQueries.HourCount;

class SettlementHourlyPartitionBoundarySelector {

	private static final UUID FIRST_UUID = new UUID(0L, 0L);

	private final BigDecimal maxRelativeLoad;

	SettlementHourlyPartitionBoundarySelector(BigDecimal maxRelativeLoad) {
		if (maxRelativeLoad.compareTo(BigDecimal.ONE) < 0) {
			throw new IllegalArgumentException("max-partition-load-ratio must be at least 1");
		}
		this.maxRelativeLoad = maxRelativeLoad;
	}

	Selection select(List<HourCount> hours, long rowsPerPartition) {
		long count = hours.stream().mapToLong(HourCount::count).sum();
		List<Long> positions = boundaryPositions(count, rowsPerPartition);
		if (positions.isEmpty()) {
			return new Selection(count, List.of(), Map.of(), "single-range", count);
		}

		List<LocatedBoundary> located = locate(hours, positions);
		HourStarts choice = chooseHourStarts(hours, located, count);
		if (!choice.boundaries().isEmpty()) {
			return new Selection(count, choice.boundaries(), Map.of(), choice.reason(), choice.largestEstimatedRows());
		}
		return new Selection(count, List.of(), groupPositionsByHour(hours, located),
			choice.reason(), choice.largestEstimatedRows());
	}

	private List<LocatedBoundary> locate(List<HourCount> hours, List<Long> positions) {
		List<LocatedBoundary> located = new ArrayList<>(positions.size());
		int hourIndex = 0;
		long precedingRows = 0;
		for (long position : positions) {
			while (position > precedingRows + hours.get(hourIndex).count()) {
				precedingRows += hours.get(hourIndex).count();
				hourIndex++;
			}
			located.add(new LocatedBoundary(hourIndex, precedingRows, position - precedingRows));
		}
		return located;
	}

	private HourStarts chooseHourStarts(List<HourCount> hours, List<LocatedBoundary> located, long count) {
		if (hours.size() <= located.size()) {
			return new HourStarts(List.of(), "too-few-populated-hours", null);
		}

		List<Boundary> boundaries = new ArrayList<>(located.size());
		int previousHour = 0;
		long previousRows = 0;
		long largest = 0;
		for (LocatedBoundary cut : located) {
			long hourRows = hours.get(cut.hourIndex()).count();
			boolean cutAtStart = useHourStart(cut, hourRows, hours.size());
			int nextHour = cutAtStart ? cut.hourIndex() : cut.hourIndex() + 1;
			if (nextHour <= previousHour) {
				return new HourStarts(List.of(), "overlapping-hour-boundaries", null);
			}
			long cumulativeRows = cut.precedingRows() + (cutAtStart ? 0 : hourRows);
			largest = Math.max(largest, cumulativeRows - previousRows);
			previousRows = cumulativeRows;
			previousHour = nextHour;
			// 가장 작은 UUID를 함께 사용하면 해당 시각의 모든 행이 뒤쪽 범위에 들어간다.
			boundaries.add(new Boundary(hours.get(nextHour).start(), FIRST_UUID));
		}

		largest = Math.max(largest, count - previousRows);
		int partitions = located.size() + 1;
		long leastPossibleMaximum = 1 + (count - 1) / partitions;
		boolean withinLimit = BigDecimal.valueOf(largest).multiply(BigDecimal.valueOf(partitions))
			.compareTo(BigDecimal.valueOf(count).multiply(maxRelativeLoad)) <= 0;
		if (largest <= leastPossibleMaximum || withinLimit) {
			return new HourStarts(boundaries, "within-load-limit", largest);
		}
		return new HourStarts(List.of(), "estimated-load-exceeds-limit", largest);
	}

	private boolean useHourStart(LocatedBoundary cut, long hourRows, int numberOfHours) {
		long rowsBeforeCut = cut.positionInHour() - 1;
		return cut.hourIndex() > 0
			&& (cut.hourIndex() == numberOfHours - 1 || rowsBeforeCut <= hourRows - rowsBeforeCut);
	}

	private Map<LocalDateTime, List<Long>> groupPositionsByHour(List<HourCount> hours, List<LocatedBoundary> located) {
		Map<LocalDateTime, List<Long>> positionsByHour = new LinkedHashMap<>();
		for (LocatedBoundary cut : located) {
			LocalDateTime hour = hours.get(cut.hourIndex()).start();
			positionsByHour.computeIfAbsent(hour, key -> new ArrayList<>()).add(cut.positionInHour());
		}
		return positionsByHour;
	}

	private record LocatedBoundary(int hourIndex, long precedingRows, long positionInHour) {
	}

	private record HourStarts(List<Boundary> boundaries, String reason, Long largestEstimatedRows) {
	}

	record Selection(
		long candidateCount,
		List<Boundary> hourStarts,
		Map<LocalDateTime, List<Long>> positionsByHour,
		String reason,
		Long largestEstimatedRows
	) {
	}
}
