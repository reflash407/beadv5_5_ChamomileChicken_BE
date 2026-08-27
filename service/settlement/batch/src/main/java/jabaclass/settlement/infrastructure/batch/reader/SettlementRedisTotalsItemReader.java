package jabaclass.settlement.infrastructure.batch.reader;

import java.util.Collections;
import java.util.Iterator;

import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;

import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.repository.SettlementAggregationBuffer;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class SettlementRedisTotalsItemReader implements ItemStreamReader<SettlementAggregationTotals> {

	private final SettlementAggregationBuffer buffer;
	private final String runKey;
	private final int pageSize;
	private Iterator<SettlementAggregationTotals> page = Collections.emptyIterator();
	private SettlementAggregationBuffer.PageReader reader;

	@Override
	public void open(ExecutionContext executionContext) {
		reader = buffer.openReader(runKey, pageSize);
	}

	@Override
	public SettlementAggregationTotals read() {
		if (!page.hasNext()) {
			page = reader.readNextPage().iterator();
		}
		if (!page.hasNext()) {
			return null;
		}
		return page.next();
	}

	@Override
	public void close() {
		if (reader != null) {
			reader.close();
		}
	}
}
