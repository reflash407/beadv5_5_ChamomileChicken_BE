package jabaclass.settlement.infrastructure.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import jabaclass.settlement.application.dto.calculation.SettlementTargetUpdate;
import jabaclass.settlement.domain.model.grade.SellerGrade;
import jabaclass.settlement.domain.model.grade.SellerGradePolicy;
import jabaclass.settlement.domain.model.grade.SellerGradeType;
import jabaclass.settlement.domain.model.grade.SellerProfile;
import jabaclass.settlement.domain.model.settlement.SettlementTarget;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculationStatus;
import jabaclass.settlement.infrastructure.batch.config.SettlementPartitionedCalculateJobConfig;
import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher;
import jabaclass.settlement.infrastructure.batch.lock.SettlementCalculationRunLock;
import jabaclass.settlement.infrastructure.persistence.SellerGradeJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerGradePolicyJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerProfileJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementCalculationJdbcRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementTargetCalculationJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementTargetJpaRepository;

@SpringBootTest(properties = {
	"spring.datasource.url=jdbc:h2:mem:settlement-partitioned;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
	"settlement.batch.calculate.rows-per-partition=2",
	"settlement.batch.calculate.chunk-size=2"
})
@ActiveProfiles({"test", "calculation-partitioned"})
class SettlementPartitionedCalculateJobTest {

	private static final String MONTH = "2026-03";
	private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 3, 10, 1, 0);
	private static final String PAYMENT_WORKER = "settlementPaymentCalculationWorkerStep:";
	private static final String REFUND_WORKER = "settlementRefundCalculationWorkerStep:";

	@Autowired
	private SettlementBatchJobLauncher launcher;
	@Autowired
	private SettlementTargetJpaRepository targets;
	@Autowired
	private SettlementTargetCalculationJpaRepository calculations;
	@Autowired
	private SellerProfileJpaRepository profiles;
	@Autowired
	private SellerGradePolicyJpaRepository policies;
	@Autowired
	private SellerGradeJpaRepository grades;
	@Autowired
	private JdbcTemplate jdbc;
	@MockitoBean
	private SettlementCalculationRunLock calculationRunLock;
	@MockitoSpyBean
	private SettlementCalculationJdbcRepository calculationWrites;

	@Test
	void restartsTheFailedRangeAndThenCalculatesRefunds() {
		when(calculationRunLock.runExclusive(any()))
			.thenAnswer(call -> call.<Supplier<JobExecution>>getArgument(0).get());
		seedPaymentsAndRefunds();
		UUID failingTarget = jdbc.queryForObject("""
			SELECT id FROM settlement_targets WHERE target_type = 'PAYMENT'
			ORDER BY occurred_at, id LIMIT 1 OFFSET 2
			""", UUID.class);
		doAnswer(call -> {
			List<SettlementTargetUpdate> updates = call.getArgument(0);
			if (updates.stream().anyMatch(update -> update.id().equals(failingTarget))) {
				throw new DataAccessResourceFailureException("injected partition write failure");
			}
			return call.callRealMethod();
		}).when(calculationWrites).updateTargets(anyList());

		UUID runId = UUID.randomUUID();
		JobExecution failed = launcher.startRequestedJob("calculate", MONTH, runId);
		assertThat(failed.getJobInstance().getJobName()).isEqualTo(expectedJobName());
		assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(workerCounts(failed, PAYMENT_WORKER))
			.containsOnlyKeys(
				PAYMENT_WORKER + "partition0", PAYMENT_WORKER + "partition1", PAYMENT_WORKER + "partition2");
		assertThat(workerCounts(failed, REFUND_WORKER)).isEmpty();
		assertThat(calculations.count()).isEqualTo(3);

		reset(calculationWrites);

		JobExecution resumed = launcher.startRequestedJob("calculate", MONTH, runId);
		assertThat(resumed.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(workerCounts(resumed, PAYMENT_WORKER))
			.containsExactlyEntriesOf(Map.of(PAYMENT_WORKER + "partition1", 2L));
		assertThat(workerCounts(resumed, REFUND_WORKER)).containsExactlyInAnyOrderEntriesOf(Map.of(
			REFUND_WORKER + "partition0", 2L, REFUND_WORKER + "partition1", 2L, REFUND_WORKER + "partition2", 1L));
		assertThat(calculations.count()).isEqualTo(10);
		assertThat(targets.findAll()).allSatisfy(target ->
			assertThat(target.getCalculationStatus()).isEqualTo(SettlementTargetCalculationStatus.CALCULATED));
	}

	protected String expectedJobName() {
		return SettlementPartitionedCalculateJobConfig.JOB_NAME;
	}

	private Map<String, Long> workerCounts(JobExecution execution, String prefix) {
		return execution.getStepExecutions().stream()
			.filter(step -> step.getStepName().startsWith(prefix))
			.collect(Collectors.toMap(StepExecution::getStepName, StepExecution::getReadCount));
	}

	private void seedPaymentsAndRefunds() {
		SellerGradePolicy policy = policies.saveAndFlush(new SellerGradePolicy(
			SellerGradeType.BASIC, 1, BigDecimal.ZERO, null, new BigDecimal("0.04"), true, PAID_AT.minusYears(1), null));
		for (int index = 0; index < 5; index++) {
			UUID seller = UUID.randomUUID();
			UUID order = UUID.randomUUID();
			UUID payment = UUID.randomUUID();
			UUID product = UUID.randomUUID();
			UUID cancellation = UUID.randomUUID();
			profiles.saveAndFlush(new SellerProfile(seller, PAID_AT.minusYears(1)));
			SellerGrade grade = SellerGrade.create(seller, policy.getId(), MONTH);
			grade.snapshotBase(BigDecimal.ZERO);
			grades.saveAndFlush(grade);

			SettlementTarget sale = SettlementTarget.forPayment(UUID.randomUUID(), MONTH, seller, order, payment,
				product, new BigDecimal("9000"), PAID_AT);
			sale.source("SALE:" + order, null, new BigDecimal("10000"), new BigDecimal("1000"),
				new BigDecimal("1000"), 2);
			SettlementTarget refund = SettlementTarget.forRefund(UUID.randomUUID(), MONTH, seller, order, payment,
				UUID.randomUUID(), product, new BigDecimal("9000"), PAID_AT.plusSeconds(1));
			refund.source("REFUND:" + cancellation, cancellation, null, null, null, 2);
			targets.saveAllAndFlush(List.of(sale, refund));
		}
	}
}
