package jabaclass.settlement.infrastructure.batch.writer;

import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;

import jabaclass.settlement.application.usecase.SettlementCalculationUseCase;
import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import lombok.RequiredArgsConstructor;

/** Processor 없이 청크 전체를 받아 IN 조회, 계산, JDBC batch 쓰기를 수행한다. */
@RequiredArgsConstructor
public class SettlementCalculationWriter implements ItemWriter<SettlementCalculationInput> {

	private final SettlementCalculationUseCase calculation;
	private final String month;

	@Override
	public void write(Chunk<? extends SettlementCalculationInput> chunk) {
		calculation.calculate(month, chunk.getItems());
	}
}
