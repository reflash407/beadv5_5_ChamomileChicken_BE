package jabaclass.settlement.infrastructure.batch.writer;

import java.util.List;
import java.util.UUID;

import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;

import jabaclass.settlement.application.dto.SettlementAggregationResult;
import jabaclass.settlement.application.usecase.SettlementAggregationUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** Job 파라미터를 가진 Step 전용 Writer. SQL과 금액 정책은 위임한다. */
@Slf4j
@RequiredArgsConstructor
public class SettlementAggregationItemWriter implements ItemWriter<UUID> {

	private final SettlementAggregationUseCase aggregation;
	private final String month;

	@Override
	public void write(Chunk<? extends UUID> chunk) {
		SettlementAggregationResult result = aggregation.aggregate(month, List.copyOf(chunk.getItems()));
		log.debug(
			"[SETTLEMENT_AGGREGATION] month={} finalized={} skipped={}",
			month,
			result.finalized(),
			result.skipped()
		);
	}
}
