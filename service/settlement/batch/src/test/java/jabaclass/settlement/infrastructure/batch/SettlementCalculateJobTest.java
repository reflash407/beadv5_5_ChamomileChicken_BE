package jabaclass.settlement.infrastructure.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;

import jabaclass.settlement.application.usecase.SettlementAggregationUseCase;
import jabaclass.settlement.domain.model.grade.SellerGrade;
import jabaclass.settlement.domain.model.grade.SellerGradePolicy;
import jabaclass.settlement.domain.model.grade.SellerGradeType;
import jabaclass.settlement.domain.model.grade.SellerProfile;
import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementTarget;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculationStatus;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher;
import jabaclass.settlement.infrastructure.batch.lock.SettlementCalculationRunLock;
import jabaclass.settlement.infrastructure.persistence.SellerGradeJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerGradePolicyJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerProfileJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerPromotionJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementCalculationJdbcRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementPromotionJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementTargetCalculationJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementTargetJpaRepository;

@SpringBootTest(properties = {"settlement.batch.calculate.chunk-size=2",
	"settlement.batch.calculate.job-name=settlementCalculateJob"})
@ActiveProfiles("test")
@DirtiesContext
class SettlementCalculateJobTest {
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
	SellerPromotionJpaRepository assignments;
	@Autowired
	SettlementPromotionJpaRepository promotions;
	@Autowired
	SettlementAggregationUseCase monthly;
	@Autowired
	JobOperator operator;
	@Autowired
	SettlementBatchJobLauncher launcher;
	@MockitoBean
	SettlementCalculationRunLock calculationRunLock;
	@Autowired
	NamedParameterJdbcTemplate sql;
	@Autowired
	PlatformTransactionManager tx;
	@MockitoSpyBean
	SettlementCalculationJdbcRepository jdbc;
	@Autowired
	@Qualifier("settlementCalculateJob")
	Job job;
	UUID seller, order, payment, product;
	LocalDateTime paid = LocalDateTime.of(
		2026,
		3,
		10,
		1,
		0
	);

	@BeforeEach
	void setup() {
		when(calculationRunLock.runExclusive(any()))
			.thenAnswer(call -> call.<Supplier<JobExecution>>getArgument(0).get());
		reset(jdbc);
		settlements.deleteAllInBatch();
		calculations.deleteAllInBatch();
		targets.deleteAllInBatch();
		grades.deleteAllInBatch();
		assignments.deleteAllInBatch();
		profiles.deleteAllInBatch();
		policies.deleteAllInBatch();
		promotions.deleteAllInBatch();
		seller = UUID.randomUUID();
		order = UUID.randomUUID();
		payment = UUID.randomUUID();
		product = UUID.randomUUID();
		profiles.saveAndFlush(new SellerProfile(seller, LocalDateTime.of(
			2026,
			1,
			1,
			0,
			0
		)));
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

	void saveSale() {
		saveGrade(businessMonth(paid));
		saveSaleWithoutGrade();
	}

	private void saveGrade(String month) {
		if (grades.findBySellerIdAndCalculatedMonth(seller, month).isEmpty()) {
			UUID policyId = policies.findAll().getFirst().getId();
			SellerGrade grade = SellerGrade.create(seller, policyId, month);
			grade.snapshotBase(BigDecimal.ZERO);
			grades.saveAndFlush(grade);
		}
	}

	private void saveSaleWithoutGrade() {
		SettlementTarget target = SettlementTarget.forPayment(
			UUID.randomUUID(),
			businessMonth(paid),
			seller,
			order,
			payment,
			product,
			new BigDecimal("9000"),
			paid
		);
		target.source(
			"SALE:" + order,
			null,
			new BigDecimal("10000"),
			new BigDecimal("1000"),
			new BigDecimal("1000"),
			2
		);

		targets.saveAndFlush(target);
	}

	void refund(String amount, LocalDateTime at) {
		UUID cancellation = UUID.randomUUID();
		SettlementTarget target = SettlementTarget.forRefund(
			UUID.randomUUID(),
			businessMonth(at),
			seller,
			order,
			payment,
			UUID.randomUUID(),
			product,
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

	JobExecution run(String month) throws Exception {
		return operator.start(job, new JobParametersBuilder().addString("settlementMonth", month)
			.addString("settlementBatchLockKey", "test-lock", false)
			.addString("run", UUID.randomUUID().toString())
			.toJobParameters());
	}

	@Test
	void paymentStepPrecedesRefundEvenWhenRefundArrivedFirst() throws Exception {
		refund("7200", paid.plusDays(1));
		assertThat(targets.findAll().getFirst().getCalculationStatus()).isEqualTo(
			SettlementTargetCalculationStatus.PENDING);
		saveSale();
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.count()).isEqualTo(2);
		assertThat(calculations.findAll()).anySatisfy(c -> {
			assertThat(c.getSettlementBaseAmount()).isEqualByComparingTo("-7200");
			assertThat(c.getFeeAmount()).isEqualByComparingTo("-288");
			assertThat(c.getOriginalPaymentTargetCalculationId()).isNotNull();
		});
		assertThat(targets.findAll()).allSatisfy(t -> {
			assertThat(t.getQuantity()).isEqualTo(2);
			assertThat(t.getCalculationStatus()).isEqualTo(SettlementTargetCalculationStatus.CALCULATED);
		});
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.count()).isEqualTo(2);
	}

	@Test
	void changingStatusAcrossSeveralCursorChunksDoesNotSkipRows() throws Exception {
		for (int n = 0; n < 9; n++) {
			order = UUID.randomUUID();
			payment = UUID.randomUUID();
			saveSale();
		}
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.count()).isEqualTo(9);
		assertThat(targets.findAll()).allSatisfy(
			t -> assertThat(t.getCalculationStatus()).isEqualTo(SettlementTargetCalculationStatus.CALCULATED));
		assertThat(grades.count()).isEqualTo(1);
	}

	@Test
	void oneChunkPersistsCalculatedAndHeldTargetsWithTheirOwnFields() throws Exception {
		UUID calculatedOrder = order;
		saveSale();
		seller = UUID.randomUUID();
		order = UUID.randomUUID();
		payment = UUID.randomUUID();
		UUID heldOrder = order;
		saveSale();

		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.count()).isEqualTo(1);
		assertThat(targets.findAll()).filteredOn(target -> target.getOrderId().equals(calculatedOrder))
			.singleElement().satisfies(target -> {
				assertThat(target.getCalculationStatus()).isEqualTo(SettlementTargetCalculationStatus.CALCULATED);
				assertThat(target.getCalculationCompletedAt()).isNotNull();
				assertThat(target.getCalculationFailedReason()).isNull();
			});
		assertThat(targets.findAll()).filteredOn(target -> target.getOrderId().equals(heldOrder))
			.singleElement().satisfies(target -> {
				assertThat(target.getCalculationStatus()).isEqualTo(SettlementTargetCalculationStatus.ON_HOLD);
				assertThat(target.getCalculationCompletedAt()).isNull();
				assertThat(target.getCalculationFailedReason()).isEqualTo("판매자 승인 프로필 대기");
			});
	}

	@Test
	void failedChunkRollsBackInsertsAndRestartReadsRemainingRowsWithoutStoredRowOffset() throws Exception {
		for (int n = 0; n < 5; n++) {
			order = UUID.randomUUID();
			payment = UUID.randomUUID();
			saveSale();
		}
		AtomicInteger chunks = new AtomicInteger();
		doAnswer(call -> {
			if (chunks.incrementAndGet() == 2) {
				throw new DataAccessResourceFailureException("second chunk failure");
			}
			return call.callRealMethod();
		}).when(jdbc).updateTargets(any());
		JobExecution first = run("2026-03");
		assertThat(first.getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(calculations.count()).isEqualTo(2); // 두 번째 청크의 insert도 롤백됨
		reset(jdbc);
		JobExecution restarted = operator.restart(first);
		assertThat(restarted.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.count()).isEqualTo(5);
		assertThat(targets.findAll()).allSatisfy(
			t -> assertThat(t.getCalculationStatus()).isEqualTo(SettlementTargetCalculationStatus.CALCULATED));
	}

	@Test
	void missingOriginalIsRetainedThenRecoversOnNextRun() throws Exception {
		refund("7200", paid.plusDays(1));
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.count()).isZero();
		assertThat(targets.findAll().getFirst().getCalculationFailedReason()).contains("원매출");
		saveSale();
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.count()).isEqualTo(2);
	}

	@Test
	void dailyRunUsesKoreanDateBoundaryAndKeepsInputCutoffOnRestart() {
		paid = LocalDateTime.of(2026, 3, 10, 14, 59, 59);
		saveSale();
		UUID includedOrder = order;

		order = UUID.randomUUID();
		payment = UUID.randomUUID();
		paid = paid.plusSeconds(1);
		saveSale();
		UUID nextDayOrder = order;

		Instant cutoff = Instant.now();
		UUID runId = UUID.randomUUID();
		doThrow(new DataAccessResourceFailureException("calculation failure")).when(jdbc).updateTargets(any());
		JobExecution first = launcher.startRequestedJob("calculate", "2026-03", runId, "2026-03-10", cutoff.toString());
		assertThat(first.getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(calculations.count()).isZero();

		reset(jdbc);
		order = UUID.randomUUID();
		payment = UUID.randomUUID();
		paid = paid.minusSeconds(1);
		saveSale();
		UUID laterArrivalOrder = order;
		sql.update("UPDATE settlement_targets SET created_at = :createdAt WHERE order_id = :orderId", Map.of(
			"createdAt", LocalDateTime.ofInstant(cutoff.plusSeconds(1), ZoneId.systemDefault()),
			"orderId", laterArrivalOrder
		));

		JobExecution restarted = launcher.startRequestedJob("calculate", "2026-03", runId);
		assertThat(restarted.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(restarted.getJobInstance().getInstanceId()).isEqualTo(first.getJobInstance().getInstanceId());
		assertThat(restarted.getJobParameters().getString("inputCutoffAt")).isEqualTo(cutoff.toString());
		assertThat(targets.findByOrderIdAndTargetType(includedOrder, SettlementTargetType.PAYMENT).orElseThrow()
			.getCalculationStatus()).isEqualTo(SettlementTargetCalculationStatus.CALCULATED);
		assertThat(targets.findByOrderIdAndTargetType(nextDayOrder, SettlementTargetType.PAYMENT).orElseThrow()
			.getCalculationStatus()).isEqualTo(SettlementTargetCalculationStatus.PENDING);
		assertThat(targets.findByOrderIdAndTargetType(laterArrivalOrder, SettlementTargetType.PAYMENT).orElseThrow()
			.getCalculationStatus()).isEqualTo(SettlementTargetCalculationStatus.PENDING);
	}

	@Test
	void refundDatedBeforePaymentIsInvalidAndExcludedFromRerunsAndAggregation() throws Exception {
		refund("7200", paid.minusSeconds(1));
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(targets.findAll().getFirst().getCalculationStatus())
			.isEqualTo(SettlementTargetCalculationStatus.ON_HOLD);

		saveSale();
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		SettlementTarget refund = targets.findByOrderIdAndTargetType(order, SettlementTargetType.REFUND)
			.orElseThrow();
		assertThat(refund.getCalculationStatus()).isEqualTo(SettlementTargetCalculationStatus.INVALID);
		assertThat(refund.getCalculationFailedReason()).contains("원결제 발생 시각보다 이릅니다");
		assertThat(calculations.count()).isEqualTo(1);

		JobExecution rerun = run("2026-03");
		assertThat(rerun.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(rerun.getStepExecutions()).allSatisfy(step -> assertThat(step.getReadCount()).isZero());

		monthly.aggregate("2026-03", List.of(settlements.findBySettlementMonth("2026-03").getFirst().getId()));
		assertThat(settlements.findBySettlementMonth("2026-03")).singleElement().satisfies(settlement -> {
			SettlementTargetCalculation payment = calculations.findAll().getFirst();
			assertThat(settlement.getCalculationCount()).isEqualTo(1);
			assertThat(settlement.getSettlementAmount()).isEqualByComparingTo(payment.getNetAmount());
			assertThat(payment.getSettlementId()).isEqualTo(settlement.getId());
		});
	}

	@Test
	void lateRefundKeepsOriginalFeeAfterPolicyChangeAndSourceMonthIsNeverDropped() throws Exception {
		saveSale();
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		monthly.aggregate("2026-03", List.of(settlements.findBySettlementMonth("2026-03").getFirst().getId()));
		Settlement sent = settlements.findBySettlementMonth("2026-03").getFirst();
		sent.completeTransfer(paid.plusDays(2));
		settlements.saveAndFlush(sent);
		policies.saveAndFlush(
			new SellerGradePolicy(
				SellerGradeType.BASIC,
				2,
				BigDecimal.ZERO,
				null,
				new BigDecimal("0.20"),
				true,
				LocalDateTime.of(
					2026,
					4,
					1,
					0,
					0
				),
				null
			));
		refund("7200", paid.plusMonths(1));
		assertThat(run("2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.findBySettlementMonth("2026-04")).singleElement().satisfies(c -> {
			assertThat(c.getAppliedFeeRate()).isEqualByComparingTo("0.04");
			assertThat(c.getFeeAmount()).isEqualByComparingTo("-288");
		});
		order = UUID.randomUUID();
		payment = UUID.randomUUID();
		saveSale(); // 이미 처리했던 과거월의 지연 매출
		assertThat(targets.findByOrderIdAndTargetType(order, SettlementTargetType.PAYMENT)
			.orElseThrow()
			.getSettlementMonth()).isEqualTo("2026-03");
		assertThat(run("2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.count()).isEqualTo(3);
		assertThat(settlements.findById(sent.getId()).orElseThrow().getSettlementAmount()).isEqualByComparingTo("8640");
	}

	@Test
	void missingSellerProfileIsHeldAndLaterApprovalUnblocksIt() throws Exception {
		profiles.deleteAllInBatch();
		saveSale();
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.count()).isZero();
		assertThat(targets.findAll().getFirst().getCalculationFailedReason()).contains("프로필");
		profiles.saveAndFlush(new SellerProfile(seller, paid.minusYears(1)));
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.count()).isEqualTo(1);
		assertThat(targets.findAll().getFirst().getCalculationFailedReason()).isNull();
	}

	@Test
	void missingMonthlyGradeIsHeldUntilGradeHasBeenPrepared() throws Exception {
		saveSaleWithoutGrade();

		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(grades.count()).isZero();
		assertThat(calculations.count()).isZero();
		assertThat(targets.findAll().getFirst().getCalculationStatus())
			.isEqualTo(SettlementTargetCalculationStatus.ON_HOLD);
		assertThat(targets.findAll().getFirst().getCalculationFailedReason()).contains("월별 등급 누락");

		saveGrade("2026-03");
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.count()).isEqualTo(1);
		assertThat(targets.findAll().getFirst().getCalculationFailedReason()).isNull();
	}

	@Test
	void firstChunkDatabaseFailureRollsBackCalculationAndLeavesExistingGrade() throws Exception {
		saveSale();
		doThrow(new DataAccessResourceFailureException("status update failed")).when(jdbc).updateTargets(any());
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(calculations.count()).isZero();
		assertThat(grades.count()).isEqualTo(1);
		assertThat(targets.findAll().getFirst().getCalculationStatus()).isEqualTo(
			SettlementTargetCalculationStatus.PENDING);
	}

	@Test
	void zeroReversalHasQuantityAndOriginalReference() throws Exception {
		saveSale();
		refund("0", paid.plusDays(1));
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.findAll()).anySatisfy(c -> {
			assertThat(c.getOriginalPaymentTargetCalculationId()).isNotNull();
			assertThat(c.getSettlementBaseAmount()).isEqualByComparingTo("0");
			assertThat(c.getFeeAmount()).isEqualByComparingTo("0");
		});
	}

	@Test
	void kstMonthBoundaryControlsCursorUpperBound() throws Exception {
		paid = LocalDateTime.of(
			2026,
			3,
			31,
			15,
			0
		); // KST 4월 1일 00시
		saveSale();
		assertThat(run("2026-03").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.count()).isZero();
		assertThat(run("2026-04").getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(calculations.findAll().getFirst().getSettlementMonth()).isEqualTo("2026-04");
	}
}
