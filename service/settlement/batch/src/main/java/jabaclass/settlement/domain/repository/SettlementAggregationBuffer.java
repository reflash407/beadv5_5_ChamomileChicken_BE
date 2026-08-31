package jabaclass.settlement.domain.repository;

import java.util.List;

import jabaclass.settlement.domain.model.SettlementCalculationForAggregation;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;

public interface SettlementAggregationBuffer {
	void open(String runKey);

	void append(String runKey, List<? extends SettlementCalculationForAggregation> rows);

	PageReader openReader(String runKey, int size);

	void close(String runKey);

	interface PageReader extends AutoCloseable {
		List<SettlementAggregationTotals> readNextPage();

		@Override
		default void close() {
		}
	}
}
