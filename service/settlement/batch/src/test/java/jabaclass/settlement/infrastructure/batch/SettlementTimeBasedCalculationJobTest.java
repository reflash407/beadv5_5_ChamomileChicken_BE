package jabaclass.settlement.infrastructure.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.domain.model.grade.SellerGrade;
import jabaclass.settlement.domain.model.grade.SellerGradePolicy;
import jabaclass.settlement.domain.model.grade.SellerGradeType;
import jabaclass.settlement.domain.model.grade.SellerProfile;
import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.model.settlement.SettlementTarget;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculationStatus;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher;
import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher.Options;
import jabaclass.settlement.infrastructure.batch.lock.SettlementCalculationRunLock;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;
import jabaclass.settlement.infrastructure.batch.reader.SettlementTimeWindowReaders;
import jabaclass.settlement.infrastructure.batch.reader.SettlementTimeWindowReaders.Candidate;
import jabaclass.settlement.infrastructure.persistence.SellerGradeJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerGradePolicyJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerProfileJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementAdjustmentJdbcRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementTargetCalculationJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementTargetJpaRepository;

@SpringBootTest(properties = "settlement.batch.calculate.chunk-size=2")
@ActiveProfiles("test")
@DirtiesContext
class SettlementTimeBasedCalculationJobTest {

	private static final String MONTH = "2026-03";

	@Autowired
	SettlementBatchJobLauncher jobs;
	@Autowired
	DataSource dataSource;
	@Autowired
	NamedParameterJdbcTemplate jdbc;
	@Autowired
	SettlementTargetJpaRepository targets;
	@Autowired
	SettlementTargetCalculationJpaRepository calculations;
	@Autowired
	SettlementJpaRepository settlements;
	@Autowired
	SellerGradePolicyJpaRepository policies;
	@Autowired
	SellerProfileJpaRepository profiles;
	@Autowired
	SellerGradeJpaRepository grades;
	@MockitoBean
	SettlementCalculationRunLock runLock;
	@MockitoSpyBean
	SettlementAdjustmentJdbcRepository adjustments;

	UUID policy;
	Instant clock;

	@BeforeEach
	void prepare() {
		when(runLock.runExclusive(any())).thenAnswer(call -> call.<Supplier<JobExecution>>getArgument(0).get());
		reset(adjustments);
		jdbc.update("DELETE FROM settlement_adjustment_history", Map.of());
		jdbc.update("DELETE FROM settlement_calculation_runs", Map.of());
		calculations.deleteAllInBatch();
		targets.deleteAllInBatch();
		settlements.deleteAllInBatch();
		grades.deleteAllInBatch();
		profiles.deleteAllInBatch();
		policies.deleteAllInBatch();

		policy = policies.saveAndFlush(new SellerGradePolicy(
			SellerGradeType.BASIC, 1, BigDecimal.ZERO, null, new BigDecimal("0.04"), true,
			LocalDateTime.of(2020, 1, 1, 0, 0), null)).getId();
		clock = Instant.now();
	}

	@Test
	void readsAnOlderPaymentFirstEvenWhenItArrivedLater() throws Exception {
		UUID seller = seller();
		createSummary(seller, SettlementStatus.PREPARING);
		UUID olderPayment = sale(seller, 10, clock.minusSeconds(10));
		UUID newerPayment = sale(seller, 11, clock.minusSeconds(30));
		SettlementCalculationWindow window = new SettlementCalculationWindow(
			MONTH, LocalDate.of(2026, 3, 11), clock);
		JdbcCursorItemReader<Candidate> reader = new SettlementTimeWindowReaders(
			dataSource, window, clock.minusSeconds(60), 2).calculation(SettlementTargetType.PAYMENT);

		reader.open(new ExecutionContext());
		try {
			assertThat(reader.read().input().id()).isEqualTo(olderPayment);
			assertThat(reader.read().input().id()).isEqualTo(newerPayment);
			assertThat(reader.read()).isNull();
		} finally {
			reader.close();
		}
	}

	@Test
	void timeBasedJobKeepsNormalTargetsUntouchedAndRecalculatesOnlyTheSourceRun() {
		UUID seller = seller();
		UUID first = sale(seller, 10, clock.minusSeconds(400));
		UUID deferred = sale(seller, 11, clock.minusSeconds(400));
		UUID later = sale(seller, 11, clock.minusSeconds(10));
		UUID firstRun = UUID.randomUUID();
		UUID secondRun = UUID.randomUUID();

		startDaily(firstRun, "2026-03-10", clock.minusSeconds(30));
		assertThat(calculations.findAll()).extracting(SettlementTargetCalculation::getSettlementTargetId).containsExactly(first);
		assertThat(targets.findById(first).orElseThrow().getCalculationStatus())
			.isEqualTo(SettlementTargetCalculationStatus.PENDING);
		UUID committedAfterCutoff = sale(seller, 10, clock.minusSeconds(40));

		startDaily(secondRun, "2026-03-11", clock.minusSeconds(20));
		assertThat(calculations.findAll()).extracting(SettlementTargetCalculation::getSettlementTargetId)
			.containsExactlyInAnyOrder(first, deferred, committedAfterCutoff);
		jdbc.update("UPDATE seller_grade_policies SET fee_rate = 0.05 WHERE id = :id", Map.of("id", policy));

		UUID replay = UUID.randomUUID();
		Options source = new Options(null, null, null, secondRun.toString(), "Correct the fee rate");
		assertThat(jobs.startRequestedJob("recalculate", MONTH, replay, source).getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(jobs.startRequestedJob("recalculate", MONTH, replay).getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.findAll()).extracting(SettlementTargetCalculation::getSettlementTargetId)
			.containsExactlyInAnyOrder(first, deferred, committedAfterCutoff).doesNotContain(later);
		assertThat(calculation(first).getFeeAmount()).isEqualByComparingTo("400");
		assertThat(calculation(deferred).getFeeAmount()).isEqualByComparingTo("500");
		assertThat(calculation(committedAfterCutoff).getFeeAmount()).isEqualByComparingTo("500");
		assertThat(calculation(deferred).getCalculationRunId()).isEqualTo(secondRun);
	}

	@Test
	void finalizedSummaryRejectsDeletingDailyCalculationResults() {
		UUID seller = seller();
		UUID target = sale(seller, 10, clock.minusSeconds(30));
		UUID originalRun = UUID.randomUUID();
		startDaily(originalRun, "2026-03-10", clock.minusSeconds(5));
		assertThat(jobs.startRequestedJob("aggregate", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		UUID calculationId = calculation(target).getId();

		Options source = new Options(null, null, null, originalRun.toString(), "Correct the fee rate");
		assertThatThrownBy(() -> jobs.startRequestedJob("recalculate", MONTH, UUID.randomUUID(), source))
			.isInstanceOf(BusinessException.class);
		assertThat(summary(seller).getSettlementAmount()).isEqualByComparingTo("9600");
		assertThat(calculation(target).getId()).isEqualTo(calculationId);
	}

	@Test
	void adjustmentAddsOnlyNewDetailsAndMergesFeeStatementsForExistingAndNewSettlements() {
		UUID existing = seller();
		UUID newcomer = seller();
		UUID existingSettlement = finalizeOriginalSale(existing);
		UUID first = sale(existing, 10, clock.minusSeconds(10));
		UUID second = sale(newcomer, 10, clock.minusSeconds(10));
		UUID run = UUID.randomUUID();

		assertThat(jobs.startRequestedJob("adjust", MONTH, run, adjustmentOptions()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		assertThat(jobs.startRequestedJob("adjust", MONTH, run).getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(jobs.startRequestedJob("adjust", MONTH, UUID.randomUUID(), adjustmentOptions()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		assertThat(summary(existing).getSettlementAmount()).isEqualByComparingTo("19200");
		assertThat(summary(existing).getCalculationCount()).isEqualTo(2);
		assertThat(summary(newcomer).getSettlementAmount()).isEqualByComparingTo("9600");
		assertThat(summary(newcomer).getStatus()).isEqualTo(SettlementStatus.CREATED);
		assertThat(calculation(first).getSettlementId()).isEqualTo(summary(existing).getId());
		assertThat(calculation(second).getSettlementId()).isEqualTo(summary(newcomer).getId());
		assertThat(jdbc.queryForList("SELECT new_settlement FROM settlement_adjustment_history WHERE run_id = :id",
			Map.of("id", run), Boolean.class)).containsExactlyInAnyOrder(false, true);
		assertThat(historyCount()).isEqualTo(2);
		SettlementFeeLine originalRate = new SettlementFeeLine(40000L, new BigDecimal("20000.00"),
			new BigDecimal("800.00"), 2);
		assertThat(feeLines(existingSettlement)).containsExactly(originalRate);
		assertThat(feeLines(summary(newcomer).getId())).containsExactly(
			new SettlementFeeLine(40000L, new BigDecimal("10000.00"), new BigDecimal("400.00"), 1));

		jdbc.update("UPDATE seller_grade_policies SET fee_rate = 0.05 WHERE id = :id", Map.of("id", policy));
		sale(existing, 11, clock.minusSeconds(10));
		assertThat(jobs.startRequestedJob("adjust", MONTH, UUID.randomUUID(), adjustmentOptions()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		assertThat(feeLines(existingSettlement)).containsExactly(originalRate,
			new SettlementFeeLine(50000L, new BigDecimal("10000.00"), new BigDecimal("500.00"), 1));
		assertThat(summary(existing).getFeeAmount()).isEqualByComparingTo("1300");
		assertThat(summary(existing).getCalculationCount()).isEqualTo(3);
		assertThat(historyCount()).isEqualTo(3);
	}

	@Test
	void paidSellerIsRejectedBeforeChangingAnyCalculationOrSummary() {
		UUID paid = seller();
		createSummary(paid, SettlementStatus.COMPLETED);
		sale(paid, 10, clock.minusSeconds(10));
		assertThatThrownBy(() -> jobs.startRequestedJob("adjust", MONTH, UUID.randomUUID(), adjustmentOptions()))
			.isInstanceOf(BusinessException.class);
		assertThat(calculations.count()).isZero();
		assertThat(historyCount()).isZero();
		assertThat(summary(paid).getSettlementAmount()).isEqualByComparingTo("960");
	}

	@Test
	void failureWritingHistoryRollsBackTheChunkAndTheSameRunCanResume() {
		UUID seller = seller();
		UUID settlementId = finalizeOriginalSale(seller);
		List<SettlementFeeLine> before = feeLines(settlementId);
		sale(seller, 10, clock.minusSeconds(10));
		UUID run = UUID.randomUUID();

		doThrow(new DataAccessResourceFailureException("history unavailable")).when(adjustments).appendHistory(any(), any());
		assertThat(jobs.startRequestedJob("adjust", MONTH, run, adjustmentOptions()).getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(summary(seller).getSettlementAmount()).isEqualByComparingTo("9600");
		assertThat(calculations.count()).isEqualTo(1);
		assertThat(feeLines(settlementId)).hasSize(1).isEqualTo(before);
		assertThat(historyCount()).isZero();
		assertThatThrownBy(() -> jobs.startRequestedJob("transfer", MONTH, UUID.randomUUID()))
			.isInstanceOf(BusinessException.class);

		reset(adjustments);
		assertThat(jobs.startRequestedJob("adjust", MONTH, run).getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(summary(seller).getSettlementAmount()).isEqualByComparingTo("19200");
		assertThat(calculations.count()).isEqualTo(2);
		assertThat(feeLines(settlementId)).containsExactly(
			new SettlementFeeLine(40000L, new BigDecimal("20000.00"), new BigDecimal("800.00"), 2));
		assertThat(historyCount()).isEqualTo(1);
	}

	private UUID finalizeOriginalSale(UUID seller) {
		sale(seller, 10, clock.minusSeconds(40));
		startDaily(UUID.randomUUID(), "2026-03-10", clock.minusSeconds(30));
		assertThat(jobs.startRequestedJob("aggregate", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		return summary(seller).getId();
	}

	private List<SettlementFeeLine> feeLines(UUID settlementId) {
		return jdbc.query("""
			SELECT rate_micros, base_amount, fee_amount, transaction_count FROM settlement_fee_statements
			WHERE settlement_id = :id ORDER BY rate_micros
			""", Map.of("id", settlementId), (row, index) -> new SettlementFeeLine(
			row.getLong("rate_micros"), row.getBigDecimal("base_amount"), row.getBigDecimal("fee_amount"),
			row.getLong("transaction_count")));
	}

	private void startDaily(UUID runId, String day, Instant cutoff) {
		assertThat(jobs.startRequestedJob("calculate", MONTH, runId, day, cutoff.toString()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
	}

	private Options adjustmentOptions() {
		return new Options(null, clock.minusSeconds(5).toString(), clock.minusSeconds(20).toString(),
			null, "Apply late settlement events");
	}

	private UUID seller() {
		UUID id = UUID.randomUUID();
		profiles.saveAndFlush(new SellerProfile(id, LocalDateTime.of(2026, 1, 1, 0, 0)));
		SellerGrade grade = SellerGrade.create(id, policy, MONTH);
		grade.snapshotBase(BigDecimal.ZERO);
		grades.saveAndFlush(grade);
		return id;
	}

	private UUID sale(UUID seller, int day, Instant createdAt) {
		UUID order = UUID.randomUUID();
		SettlementTarget target = SettlementTarget.forPayment(UUID.randomUUID(), MONTH, seller, order, UUID.randomUUID(),
			UUID.randomUUID(), new BigDecimal("10000"), LocalDateTime.of(2026, 3, day, 1, 0));
		target.source("SALE:" + order, null, new BigDecimal("10000"), BigDecimal.ZERO, BigDecimal.ZERO, 1);
		UUID id = targets.saveAndFlush(target).getId();
		jdbc.update("UPDATE settlement_targets SET created_at = :createdAt WHERE id = :id",
			Map.of("createdAt", LocalDateTime.ofInstant(createdAt, ZoneId.systemDefault()), "id", id));
		return id;
	}

	private void createSummary(UUID seller, SettlementStatus status) {
		Settlement settlement = new Settlement(seller, MONTH, new BigDecimal("1000"), new BigDecimal("40"),
			new BigDecimal("0.04"), new BigDecimal("960"), status);
		settlement.snapshotCount(1);
		settlements.saveAndFlush(settlement);
	}

	private Settlement summary(UUID seller) {
		return settlements.findBySettlementMonth(MONTH).stream()
			.filter(value -> value.getSellerId().equals(seller)).findFirst().orElseThrow();
	}

	private SettlementTargetCalculation calculation(UUID target) {
		return calculations.findAll().stream().filter(row -> row.getSettlementTargetId().equals(target))
			.findFirst().orElseThrow();
	}

	private long historyCount() {
		return jdbc.queryForObject("SELECT COUNT(*) FROM settlement_adjustment_history", Map.of(), Long.class);
	}
}
