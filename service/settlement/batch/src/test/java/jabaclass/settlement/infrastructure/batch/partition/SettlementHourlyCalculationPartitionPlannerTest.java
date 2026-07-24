package jabaclass.settlement.infrastructure.batch.partition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationPartitioner.Plan;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationRange.Boundary;
import jabaclass.settlement.infrastructure.batch.partition.SettlementHourlyPlanningQueries.HourCount;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;

@ExtendWith(MockitoExtension.class)
class SettlementHourlyCalculationPartitionPlannerTest {

	private static final long ROWS_PER_PARTITION = 1_000_000;
	private static final LocalDateTime HOUR = LocalDateTime.of(2026, 3, 10, 10, 0);
	private static final SettlementCalculationWindow WINDOW = new SettlementCalculationWindow(
		"2026-03", LocalDate.of(2026, 3, 10), Instant.parse("2026-03-11T00:00:00Z"));
	private static final SettlementTargetType PAYMENT = SettlementTargetType.PAYMENT;

	@Mock
	private SettlementHourlyPlanningQueries candidates;

	private SettlementHourlyCalculationPartitionPlanner planner;

	@BeforeEach
	void setUp() {
		SettlementHourlyPartitionBoundarySelector boundarySelector =
			new SettlementHourlyPartitionBoundarySelector(new BigDecimal("1.4"));
		planner = new SettlementHourlyCalculationPartitionPlanner(candidates, boundarySelector);
	}

	@Test
	void usesOneHourlyQueryWhenTheClosestHourKeepsTheLoadsBalanced() {
		when(candidates.countByHour(WINDOW, PAYMENT)).thenReturn(List.of(
			new HourCount(HOUR.minusHours(1), 900_000), new HourCount(HOUR, 300_000),
			new HourCount(HOUR.plusHours(1), 800_000)));

		Plan plan = planner.plan(WINDOW, PAYMENT, ROWS_PER_PARTITION);

		assertThat(plan.candidateCount()).isEqualTo(2_000_000);
		assertThat(plan.boundaries()).containsExactly(new Boundary(HOUR, new UUID(0L, 0L)));
		verify(candidates).countByHour(WINDOW, PAYMENT);
		verifyNoMoreInteractions(candidates);
	}

	@Test
	void findsTheBoundaryInsideTheHourWhenNinetyPercentOfTargetsShareIt() {
		when(candidates.countByHour(WINDOW, PAYMENT)).thenReturn(List.of(
			new HourCount(HOUR.minusHours(1), 100_000), new HourCount(HOUR, 1_800_000),
			new HourCount(HOUR.plusHours(1), 100_000)));
		Boundary expected = new Boundary(HOUR.plusMinutes(12), UUID.randomUUID());
		List<Long> offsets = List.of(900_001L);
		when(candidates.findBoundariesWithinHour(WINDOW, PAYMENT, HOUR, offsets)).thenReturn(List.of(expected));

		Plan plan = planner.plan(WINDOW, PAYMENT, ROWS_PER_PARTITION);

		assertThat(plan.candidateCount()).isEqualTo(2_000_000);
		assertThat(plan.boundaries()).containsExactly(expected);
		verify(candidates).countByHour(WINDOW, PAYMENT);
		verify(candidates).findBoundariesWithinHour(WINDOW, PAYMENT, HOUR, offsets);
		verifyNoMoreInteractions(candidates);
	}

	@Test
	void retrievesMultipleBoundariesInOneQueryWhenTheyFallInTheSameHour() {
		when(candidates.countByHour(WINDOW, PAYMENT)).thenReturn(List.of(new HourCount(HOUR, 3_000_000)));
		Boundary first = new Boundary(HOUR, new UUID(0L, 1L));
		Boundary second = new Boundary(HOUR, new UUID(0L, 2L));
		List<Long> offsets = List.of(1_000_001L, 2_000_001L);
		when(candidates.findBoundariesWithinHour(WINDOW, PAYMENT, HOUR, offsets)).thenReturn(List.of(first, second));

		Plan plan = planner.plan(WINDOW, PAYMENT, ROWS_PER_PARTITION);

		assertThat(plan.boundaries()).containsExactly(first, second);
		verify(candidates).countByHour(WINDOW, PAYMENT);
		verify(candidates).findBoundariesWithinHour(WINDOW, PAYMENT, HOUR, offsets);
		verifyNoMoreInteractions(candidates);
	}
}
