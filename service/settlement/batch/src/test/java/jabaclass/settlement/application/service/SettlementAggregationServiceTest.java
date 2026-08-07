package jabaclass.settlement.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import jabaclass.settlement.application.dto.SettlementAggregationResult;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.SettlementAggregationRepository;

class SettlementAggregationServiceTest {

	@Test
	void sumsAndFinalizesUsingSettlementIds() {
		SettlementAggregationRepository repository = mock(SettlementAggregationRepository.class);
		SettlementAggregationService service = new SettlementAggregationService(repository);
		UUID firstId = UUID.randomUUID();
		UUID secondId = UUID.randomUUID();
		List<SettlementAggregationTotals> totals = List.of(
			new SettlementAggregationTotals(firstId, new BigDecimal("100"), new BigDecimal("4"),
				new BigDecimal("96"), 2),
			new SettlementAggregationTotals(secondId, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 2)
		);
		when(repository.sumCalculations(Set.of(firstId, secondId))).thenReturn(totals);
		when(repository.finalizeSettlements("2026-03", totals, SettlementStatus.PREPARING, SettlementStatus.CREATED)).thenReturn(2);

		SettlementAggregationResult result = service.aggregate("2026-03", List.of(firstId, secondId));

		assertThat(result.finalized()).isEqualTo(2);
		assertThat(result.skipped()).isZero();
		verify(repository).finalizeSettlements("2026-03", totals, SettlementStatus.PREPARING, SettlementStatus.CREATED);
	}
}
