package jabaclass.settlement.infrastructure.persistence.redis;

import java.util.List;

import jabaclass.settlement.domain.model.SettlementCalculationForAggregation;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.repository.SettlementAggregationBuffer;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class SettlementRedisBufferWithFeeStatements implements SettlementAggregationBuffer {

	private final SettlementAggregationBuffer buffer;
	private final SettlementRedisFeeStatements fees;

	@Override
	public void open(String runKey) {
		buffer.open(runKey);
	}

	@Override
	public void append(String runKey, List<? extends SettlementCalculationForAggregation> rows) {
		buffer.append(runKey, rows);
		fees.append(runKey, rows);
	}

	@Override
	public PageReader openReader(String runKey, int size) {
		PageReader reader = buffer.openReader(runKey, size);
		return new PageReader() {
			@Override
			public List<SettlementAggregationTotals> readNextPage() {
				return fees.attach(runKey, reader.readNextPage());
			}

			@Override
			public void close() {
				reader.close();
			}
		};
	}

	@Override
	public void close(String runKey) {
		try {
			fees.clear(runKey);
		} finally {
			buffer.close(runKey);
		}
	}
}
