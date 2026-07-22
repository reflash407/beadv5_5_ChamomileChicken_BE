package jabaclass.settlement.infrastructure.batch.partition;

import java.util.ArrayList;
import java.util.List;

import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationPartitioner.Plan;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;

public interface SettlementCalculationPartitionPlanner {

	Plan plan(SettlementCalculationWindow window, SettlementTargetType type, long rowsPerPartition);

	static List<Long> boundaryPositions(long count, long rowsPerPartition) {
		if (count <= rowsPerPartition) {
			return List.of();
		}

		int partitionCount = Math.toIntExact(1 + (count - 1) / rowsPerPartition);
		long baseSize = count / partitionCount;
		long extraRows = count % partitionCount;
		List<Long> positions = new ArrayList<>(partitionCount - 1);
		long nextPosition = 1;
		for (int index = 0; index < partitionCount - 1; index++) {
			nextPosition += baseSize + (index < extraRows ? 1 : 0);
			positions.add(nextPosition);
		}
		return positions;
	}
}
