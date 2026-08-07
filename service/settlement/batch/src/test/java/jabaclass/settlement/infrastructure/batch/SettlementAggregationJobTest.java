package jabaclass.settlement.infrastructure.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import jabaclass.settlement.application.usecase.SettlementAggregationUseCase;
import jabaclass.settlement.domain.model.grade.SellerGrade;
import jabaclass.settlement.domain.model.grade.SellerGradePolicy;
import jabaclass.settlement.domain.model.grade.SellerGradeType;
import jabaclass.settlement.domain.model.grade.SellerProfile;
import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.model.settlement.SettlementTarget;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculationStatus;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher;
import jabaclass.settlement.infrastructure.batch.lock.SettlementCalculationRunLock;
import jabaclass.settlement.infrastructure.persistence.SellerGradeJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerGradePolicyJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerProfileJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerPromotionJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementAggregationJdbcRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementTargetCalculationJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementTargetJpaRepository;

@SpringBootTest(properties = {"settlement.batch.calculate.chunk-size=2", "settlement.batch.aggregate.chunk-size=2"})
@ActiveProfiles("test")
@DirtiesContext
class SettlementAggregationJobTest {
	@Autowired
	SettlementTargetJpaRepository targets;
	@Autowired
	SettlementTargetCalculationJpaRepository calculations;
	@Autowired
	SettlementJpaRepository settlements;
	@Autowired
	SellerGradeJpaRepository grades;
	@Autowired
	SellerGradePolicyJpaRepository policies;
	@Autowired
	SellerProfileJpaRepository profiles;
	@Autowired
	SellerPromotionJpaRepository promotions;
	@Autowired
	SettlementAggregationUseCase aggregation;
	@Autowired
	JobOperator operator;
	@Autowired
	SettlementBatchJobLauncher launcher;
	@MockitoBean
	SettlementCalculationRunLock calculationRunLock;
	@Autowired
	NamedParameterJdbcTemplate sql;
	@MockitoSpyBean
	SettlementAggregationJdbcRepository repository;
	@Autowired
	@Qualifier("settlementCalculateJob")
	Job calculateJob;
	@Autowired
	@Qualifier("settlementAggregationJob")
	Job aggregateJob;
	LocalDateTime march = LocalDateTime.of(
		2026,
		3,
		10,
		0,
		0
	);

	record Sale(UUID seller, UUID order, UUID payment, UUID product) {
	}

	@BeforeEach
	void setup() {
		when(calculationRunLock.runExclusive(any()))
			.thenAnswer(call -> call.<Supplier<JobExecution>>getArgument(0).get());
		reset(repository);
		calculations.deleteAllInBatch();
		settlements.deleteAllInBatch();
		targets.deleteAllInBatch();
		grades.deleteAllInBatch();
		promotions.deleteAllInBatch();
		profiles.deleteAllInBatch();
		policies.deleteAllInBatch();
		policies.saveAndFlush(
			new SellerGradePolicy(
				SellerGradeType.BASIC,
				1,
				BigDecimal.ZERO,
				null,
				new BigDecimal("0.04"),
				true,
				LocalDateTime.of(
					2020,
					1,
					1,
					0,
					0
				),
				null
			));
	}

	UUID seller() {
		UUID id = UUID.randomUUID();
		profiles.saveAndFlush(new SellerProfile(id, LocalDateTime.of(
			2025,
			1,
			1,
			0,
			0
		)));
		return id;
	}

	Sale sale(UUID seller, LocalDateTime at) {
		String month = businessMonth(at);
		if (grades.findBySellerIdAndCalculatedMonth(seller, month).isEmpty()) {
			UUID policyId = policies.findAll().getFirst().getId();
			SellerGrade grade = SellerGrade.create(seller, policyId, month);
			grade.snapshotBase(BigDecimal.ZERO);
			grades.saveAndFlush(grade);
		}

		Sale sale = new Sale(seller, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
		BigDecimal amount = new BigDecimal("10000");

		SettlementTarget target = SettlementTarget.forPayment(
			UUID.randomUUID(),
			businessMonth(at),
			sale.seller(),
			sale.order(),
			sale.payment(),
			sale.product(),
			amount,
			at
		);
		target.source(
			"SALE:" + sale.order(),
			null,
			amount,
			BigDecimal.ZERO,
			BigDecimal.ZERO,
			2
		);

		targets.saveAndFlush(target);

		return sale;
	}

	void refund(Sale sale, String amount, LocalDateTime at) {
		UUID cancellation = UUID.randomUUID();
		SettlementTarget target = SettlementTarget.forRefund(
			UUID.randomUUID(),
			businessMonth(at),
			sale.seller(),
			sale.order(),
			sale.payment(),
			UUID.randomUUID(),
			sale.product(),
			new BigDecimal(amount),
			at
		);
		target.source("REFUND:" + cancellation, cancellation, null, null, null, 2);

		targets.saveAndFlush(target);
	}

	private String businessMonth(LocalDateTime at) {
		return YearMonth.from(
			at.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Asia/Seoul"))
		).toString();
	}

	JobExecution run(Job job, String month) throws Exception {
		return operator.start(job, new JobParametersBuilder().addString("settlementMonth", month)
			.addString("run", UUID.randomUUID().toString())
			.addString("settlementBatchLockKey", "test-lock", false).toJobParameters());
	}

	Settlement summary(UUID seller, String month) {
		return settlements.findBySettlementMonth(month)
			.stream()
			.filter(s -> s.getSellerId().equals(seller))
			.findFirst()
			.orElseThrow();
	}

	@Test
	void sumsSignedFeesAndNetsForTheIdAssignedByJob1() throws Exception {
		UUID seller = seller();
		Sale first = sale(seller, march);
		sale(seller, march);
		refund(first, "8000", march.plusDays(1));
		assertThat(run(calculateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		Settlement prepared = summary(seller, "2026-03");
		assertThat(prepared.getStatus()).isEqualTo(SettlementStatus.PREPARING);
		assertThat(calculations.findAll()).hasSize(3).allSatisfy(calculation ->
			assertThat(calculation.getSettlementId()).isEqualTo(prepared.getId()));
		assertThat(run(aggregateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		Settlement result = summary(seller, "2026-03");
		assertThat(result.getOriginalAmount()).isEqualByComparingTo("12000");
		assertThat(result.getFeeAmount()).isEqualByComparingTo("480");
		assertThat(result.getSettlementAmount()).isEqualByComparingTo("11520");
		assertThat(result.getCalculationCount()).isEqualTo(3);
		assertThat(calculations.findAll()).allSatisfy(c -> {
			assertThat(c.getSettlementId()).isEqualTo(result.getId());
			assertThat(c.getAggregatedAt()).isNotNull();
		});
		assertThat(run(aggregateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(settlements.count()).isEqualTo(1);
	}

	@Test
	void storesMultipleFeeRatesSeparatelyIncludingZeroAndUnrecorded() throws Exception {
		UUID seller = seller();
		sale(seller, march);
		sale(seller, march);
		sale(seller, march);
		assertThat(run(calculateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		List<SettlementTargetCalculation> rows = calculations.findAll();
		sql.update("UPDATE settlement_target_calculations SET applied_fee_rate = NULL WHERE id = :id",
			Map.of("id", rows.get(0).getId()));
		sql.update("""
			UPDATE settlement_target_calculations
			SET applied_fee_rate = 0, fee_amount = 0, net_amount = settlement_base_amount WHERE id = :id
			""", Map.of("id", rows.get(1).getId()));

		assertThat(run(aggregateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(run(aggregateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		List<Long> rates = sql.queryForList("""
			SELECT rate_micros FROM settlement_fee_statements
			WHERE settlement_id = :id AND transaction_count = 1 ORDER BY rate_micros
			""", Map.of("id", summary(seller, "2026-03").getId()), Long.class);
		assertThat(rates).containsExactly(-1L, 0L, 40000L);
	}

	@Test
	void writesFeeStatementsOnlyForSettlementsUpdatedByTheBulkStatement() {
		Settlement first = saveSettlement("2026-03", SettlementStatus.PREPARING);
		Settlement second = saveSettlement("2026-03", SettlementStatus.PREPARING);
		Settlement otherMonth = saveSettlement("2026-04", SettlementStatus.PREPARING);
		Settlement finalized = saveSettlement("2026-03", SettlementStatus.CREATED);

		BigDecimal gross = new BigDecimal("100.25");
		BigDecimal fee = new BigDecimal("4.01");
		List<SettlementAggregationTotals> totals = List.of(first, second, otherMonth, finalized).stream()
			.map(settlement -> new SettlementAggregationTotals(
				settlement.getId(), gross, fee, gross.subtract(fee), 1,
				List.of(new SettlementFeeLine(40_000, gross, fee, 1))
			))
			.toList();

		assertThat(aggregation.finalizeSettlements("2026-03", totals)).isEqualTo(2);
		assertThat(aggregation.finalizeSettlements("2026-03", totals)).isZero();

		List<UUID> feeStatementIds = sql.query(
			"SELECT settlement_id FROM settlement_fee_statements",
			(row, index) -> row.getObject("settlement_id", UUID.class)
		);
		assertThat(feeStatementIds).containsExactlyInAnyOrder(first.getId(), second.getId());
		assertThat(settlements.findById(first.getId()).orElseThrow().getSettlementAmount()).isEqualByComparingTo("96.24");
		assertThat(settlements.findById(otherMonth.getId()).orElseThrow().getStatus()).isEqualTo(SettlementStatus.PREPARING);
	}

	private Settlement saveSettlement(String month, SettlementStatus status) {
		return settlements.saveAndFlush(new Settlement(
			UUID.randomUUID(), month, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, status
		));
	}

	@Test
	void cursorAcrossSellerChunksAndSameJobRestartDoesNotSkipRemainingSellers() throws Exception {
		for (int i = 0; i < 5; i++) {
			sale(seller(), march);
		}
		assertThat(run(calculateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		AtomicInteger chunks = new AtomicInteger();
		doAnswer(call -> {
			int finalized = (int)call.callRealMethod();
			if (chunks.incrementAndGet() == 2) {
				throw new DataAccessResourceFailureException("after second chunk update");
			}
			return finalized;
		}).when(repository).finalizeSettlements(any(), any(), any(), any());
		JobExecution failed = run(aggregateJob, "2026-03");
		assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(settlements.findBySettlementMonthAndStatus("2026-03", SettlementStatus.CREATED)).hasSize(2);
		assertThat(settlements.findBySettlementMonthAndStatus("2026-03", SettlementStatus.PREPARING)).hasSize(3);
		assertThat(calculations.findAll()).hasSize(5)
			.allSatisfy(calculation -> assertThat(calculation.getSettlementId()).isNotNull());
		assertThat(sql.queryForObject("SELECT count(*) FROM settlement_fee_statements", Map.of(), Long.class))
			.isEqualTo(2L);
		reset(repository);
		assertThat(operator.restart(failed).getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(settlements.findBySettlementMonthAndStatus("2026-03", SettlementStatus.CREATED)).hasSize(5);
		assertThat(calculations.findAll()).allSatisfy(c -> assertThat(c.getSettlementId()).isNotNull());
	}

	@Test
	void lateMarchSaleGoesIntoAprilAndDetailsFollowTheActualSettlementId() throws Exception {
		UUID seller = seller();
		sale(seller, march);
		run(calculateJob, "2026-03");
		run(aggregateJob, "2026-03");
		Settlement original = summary(seller, "2026-03");
		original.completeTransfer(march.plusDays(2));
		settlements.saveAndFlush(original);
		Sale late = sale(seller, march.plusHours(1));
		run(calculateJob, "2026-03");
		run(aggregateJob, "2026-03");
		assertThat(summary(seller, "2026-03").getCalculationCount()).isEqualTo(1);
		assertThat(run(calculateJob, "2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(run(aggregateJob, "2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		Settlement april = summary(seller, "2026-04");
		assertThat(april.getOriginalAmount()).isEqualByComparingTo("10000");
		assertThat(april.getCalculationCount()).isEqualTo(1);
		assertThat(calculations.findBySettlementIdAndSellerId(original.getId(), seller, PageRequest.of(0, 20))
			.getContent()).hasSize(1);
		assertThat(calculations.findBySettlementIdAndSellerId(april.getId(), seller, PageRequest.of(0, 20))
			.getContent()).singleElement().satisfies(calculation ->
			assertThat(targets.findById(calculation.getSettlementTargetId()).orElseThrow().getOrderId())
				.isEqualTo(late.order()));
		assertThat(calculations.findBySettlementMonth("2026-03")).hasSize(2);
		assertThat(summary(seller, "2026-03").getStatus()).isEqualTo(SettlementStatus.COMPLETED);
	}

	@Test
	void refundAfterPayoutKeepsOriginalFeeAndNegativeSettlementIsStoredButHeld() throws Exception {
		UUID seller = seller();
		Sale sale = sale(seller, march);
		run(calculateJob, "2026-03");
		run(aggregateJob, "2026-03");
		Settlement old = summary(seller, "2026-03");
		old.completeTransfer(march.plusDays(1));
		settlements.saveAndFlush(old);
		policies.saveAndFlush(
			new SellerGradePolicy(
				SellerGradeType.BASIC,
				2,
				BigDecimal.ZERO,
				null,
				new BigDecimal("0.20"),
				true,
				LocalDateTime.of(
					2020,
					1,
					1,
					0,
					0
				),
				null
			));
		refund(sale, "8000", march.plusMonths(1));
		assertThat(run(calculateJob, "2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(run(aggregateJob, "2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		Settlement refund = summary(seller, "2026-04");
		assertThat(refund.getOriginalAmount()).isEqualByComparingTo("-8000");
		assertThat(refund.getFeeAmount()).isEqualByComparingTo("-320");
		assertThat(sql.queryForObject("""
			SELECT fee_amount FROM settlement_fee_statements
			WHERE settlement_id = :id AND rate_micros = 40000 AND transaction_count = 1
			""", Map.of("id", refund.getId()), BigDecimal.class)).isEqualByComparingTo("-320");
		assertThat(refund.getSettlementAmount()).isEqualByComparingTo("-7680");
		assertThat(refund.getStatus()).isEqualTo(SettlementStatus.CREATED);
		assertThat(grades.findBySellerIdAndCalculatedMonth(seller, "2026-04")).isEmpty();
		assertThat(summary(seller, "2026-03").getSettlementAmount()).isEqualByComparingTo("9600");
	}

	@Test
	void zeroNetIsPreservedWithAllMemberships() throws Exception {
		UUID seller = seller();
		Sale s = sale(seller, march);
		refund(s, "10000", march.plusDays(1));
		run(calculateJob, "2026-03");
		assertThat(run(aggregateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		Settlement zero = summary(seller, "2026-03");
		assertThat(zero.getSettlementAmount()).isEqualByComparingTo("0");
		assertThat(zero.getCalculationCount()).isEqualTo(2);
		assertThat(zero.getStatus()).isEqualTo(SettlementStatus.CREATED);
	}

	@Test
	void aggregatesCalculatedRowsEvenWhenTheSellerHasAnUncalculatedRefund() throws Exception {
		UUID first = seller(), second = seller();
		Sale s = sale(first, march);
		sale(second, march);
		assertThat(run(calculateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		refund(s, "8000", march.plusDays(1));
		assertThat(run(aggregateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		Settlement marchSettlement = summary(first, "2026-03");
		assertThat(marchSettlement.getOriginalAmount()).isEqualByComparingTo("10000");
		assertThat(marchSettlement.getCalculationCount()).isEqualTo(1);
		assertThat(calculations.findAll()).filteredOn(c -> c.getSellerId().equals(first)).singleElement()
			.satisfies(c -> assertThat(c.getSettlementId()).isEqualTo(marchSettlement.getId()));
		assertThat(summary(second, "2026-03").getOriginalAmount()).isEqualByComparingTo("10000");

		assertThat(run(calculateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(run(aggregateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(summary(first, "2026-03").getOriginalAmount()).isEqualByComparingTo("10000");
		assertThat(run(calculateJob, "2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(run(aggregateJob, "2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(summary(first, "2026-04").getOriginalAmount()).isEqualByComparingTo("-8000");
	}

	@Test
	void aggregatesCommittedCalculationWithoutSourceTargetOrMonthlyGrade() throws Exception {
		UUID seller = seller();
		sale(seller, march);
		assertThat(run(calculateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		targets.deleteAllInBatch();
		grades.deleteAllInBatch();

		assertThat(run(aggregateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		Settlement settlement = summary(seller, "2026-03");
		assertThat(settlement.getOriginalAmount()).isEqualByComparingTo("10000");
		assertThat(settlement.getFeeAmount()).isEqualByComparingTo("400");
		assertThat(settlement.getSettlementAmount()).isEqualByComparingTo("9600");
		assertThat(settlement.getCalculationCount()).isEqualTo(1);
		assertThat(grades.count()).isZero();
		assertThat(calculations.findAll()).singleElement()
			.satisfies(calculation -> assertThat(calculation.getSettlementId()).isEqualTo(settlement.getId()));
	}

	@Test
	void dailyPreparationReusesExistingIdAndCreatesOneForANewSeller() throws Exception {
		UUID firstSeller = seller();
		sale(firstSeller, march);
		assertThat(run(calculateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		UUID firstId = summary(firstSeller, "2026-03").getId();

		UUID secondSeller = seller();
		sale(firstSeller, march.plusDays(1));
		sale(secondSeller, march.plusDays(1));
		assertThat(run(calculateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		UUID secondId = summary(secondSeller, "2026-03").getId();

		assertThat(settlements.findBySettlementMonth("2026-03")).hasSize(2);
		assertThat(calculations.findAll()).filteredOn(row -> row.getSellerId().equals(firstSeller))
			.hasSize(2).allSatisfy(row -> assertThat(row.getSettlementId()).isEqualTo(firstId));
		assertThat(calculations.findAll()).filteredOn(row -> row.getSellerId().equals(secondSeller))
			.singleElement().satisfies(row -> assertThat(row.getSettlementId()).isEqualTo(secondId));
	}

	@Test
	void legacyCalculationIsLinkedByJob1AndIncludedInTheNextMonth() throws Exception {
		UUID seller = seller();
		sale(seller, march);
		assertThat(run(calculateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		UUID calculationId = calculations.findAll().getFirst().getId();
		sql.update("UPDATE settlement_target_calculations SET settlement_id = NULL, aggregated_at = NULL WHERE id = :id",
			Map.of("id", calculationId));
		settlements.deleteAllInBatch();

		assertThat(run(calculateJob, "2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(run(aggregateJob, "2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);

		Settlement result = summary(seller, "2026-04");
		assertThat(result.getSettlementAmount()).isEqualByComparingTo("9600");
		assertThat(calculations.findAll()).singleElement().satisfies(row -> {
			assertThat(row.getId()).isEqualTo(calculationId);
			assertThat(row.getSettlementId()).isEqualTo(result.getId());
			assertThat(row.getSettlementMonth()).isEqualTo("2026-03");
		});
	}

	@Test
	void finalizedMonthSkipsBothReadersEvenWhenAnotherSellerIsStillPreparing() throws Exception {
		UUID firstSeller = seller();
		UUID secondSeller = seller();
		sale(firstSeller, march);
		sale(secondSeller, march);
		assertThat(run(calculateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);

		aggregation.aggregate("2026-03", List.of(summary(firstSeller, "2026-03").getId()));
		UUID pendingSettlementId = summary(secondSeller, "2026-03").getId();
		sql.update("""
			UPDATE settlement_target_calculations
			SET settlement_id = NULL, aggregated_at = NULL
			WHERE settlement_id = :id
			""", Map.of("id", pendingSettlementId));
		Sale late = sale(secondSeller, march.plusDays(1));

		assertThat(run(calculateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.findAll()).filteredOn(row -> row.getSellerId().equals(secondSeller))
			.singleElement().satisfies(row -> assertThat(row.getSettlementId()).isNull());
		assertThat(targets.findByOrderIdAndTargetType(late.order(), SettlementTargetType.PAYMENT).orElseThrow()
			.getCalculationStatus()).isEqualTo(SettlementTargetCalculationStatus.PENDING);
	}

	@Test
	void concurrentAggregationOfSameSellerCannotPayTheSameCalculationTwice() throws Exception {
		UUID seller = seller();
		sale(seller, march);
		run(calculateJob, "2026-03");
		UUID settlementId = summary(seller, "2026-03").getId();
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CyclicBarrier barrier = new CyclicBarrier(2);
		try {
			ArrayList<Future<?>> tasks = new ArrayList<Future<?>>();
			for (String month : List.of("2026-03", "2026-04")) {
				tasks.add(executor.submit(() -> {
					try {
						barrier.await(5, TimeUnit.SECONDS);
					} catch (Exception e) {
						throw new RuntimeException(e);
					}
					aggregation.aggregate(month, List.of(settlementId));
				}));
			}
			for (Future<?> task : tasks) {
				task.get(10, TimeUnit.SECONDS);
			}
			assertThat(settlements.count()).isEqualTo(1);
			assertThat(settlements.findAll().getFirst().getOriginalAmount()).isEqualByComparingTo("10000");
			assertThat(calculations.findAll().getFirst().getSettlementId()).isEqualTo(
				settlements.findAll().getFirst().getId());
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void delayedOldSourceMonthCanBeAggregatedAndLaterSalesUsePreparedGrade() throws Exception {
		UUID seller = seller();
		sale(seller, march.minusMonths(2));
		run(calculateJob, "2026-03");
		assertThat(run(aggregateJob, "2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(summary(seller, "2026-03").getOriginalAmount()).isEqualByComparingTo("10000");
		assertThat(settlements.findBySettlementMonth("2026-01")).isEmpty();
		UUID policyId = policies.findAll().getFirst().getId();
		SellerGrade grade = SellerGrade.create(seller, policyId, "2026-04");
		grade.snapshotBase(new BigDecimal("10000"));
		grades.saveAndFlush(grade);
		sale(seller, march.plusMonths(1));
		assertThat(run(calculateJob, "2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.findBySettlementMonth("2026-04")).hasSize(1);
		assertThat(grades.findBySellerIdAndCalculatedMonth(seller, "2026-04")
			.orElseThrow()
			.getGradeBaseAmount()).isEqualByComparingTo("10000");
	}

	@Test
	void olderAggregationCannotInsertABackdatedSummaryAfterALaterMonthWasFixed() throws Exception {
		UUID seller = seller();
		sale(seller, march.minusMonths(2));
		run(calculateJob, "2026-03");
		run(aggregateJob, "2026-03");
		sale(seller, march.minusMonths(2).plusDays(1));
		run(calculateJob, "2026-01");
		assertThat(run(aggregateJob, "2026-02").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(settlements.findBySettlementMonth("2026-02")).isEmpty();
		assertThat(run(calculateJob, "2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(run(aggregateJob, "2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(summary(seller, "2026-04").getOriginalAmount()).isEqualByComparingTo("10000");
	}

	@Test
	void rerunLeavesExistingSettlementUnchanged() throws Exception {
		UUID seller = seller();
		sale(seller, march);
		run(calculateJob, "2026-03");
		run(aggregateJob, "2026-03");
		Settlement saved = summary(seller, "2026-03");
		sql.update("update settlements set settlement_amount=settlement_amount+1 where id=:id",
			Map.of("id", saved.getId()));
		JobExecution rerun = run(aggregateJob, "2026-03");
		assertThat(rerun.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(settlements.count()).isEqualTo(1);
		assertThat(summary(seller, "2026-03").getSettlementAmount()).isEqualByComparingTo("9601");
	}

	@Test
	void onlyEndedMonthsCanBeAggregated() {
		assertThatThrownBy(() -> run(aggregateJob, YearMonth.now(ZoneId.of("Asia/Seoul")).toString()))
			.isInstanceOf(InvalidJobParametersException.class);
		assertThatThrownBy(() -> operator.start(aggregateJob,
			new JobParametersBuilder().toJobParameters()))
			.isInstanceOf(InvalidJobParametersException.class);
	}

	@Test
	void aggregatesPreparedCalculationsWithoutAMonthEndExecution() {
		UUID seller = seller();
		sale(seller, march);

		assertThat(launcher.startRequestedJob("calculate", "2026-03", UUID.randomUUID(), "2026-03-30", null)
			.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(summary(seller, "2026-03").getStatus()).isEqualTo(SettlementStatus.PREPARING);
		assertThat(launcher.startRequestedJob("aggregate", "2026-03", UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		assertThat(summary(seller, "2026-03").getStatus()).isEqualTo(SettlementStatus.CREATED);
	}
}
