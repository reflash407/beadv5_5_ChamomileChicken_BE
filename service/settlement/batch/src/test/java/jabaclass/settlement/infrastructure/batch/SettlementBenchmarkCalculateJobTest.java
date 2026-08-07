package jabaclass.settlement.infrastructure.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.when;

import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import jabaclass.settlement.SettlementBatchApplication;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher;
import jabaclass.settlement.infrastructure.batch.lock.SettlementCalculationRunLock;

@SpringBootTest(classes = SettlementBatchApplication.class, properties =
	"spring.datasource.url=jdbc:h2:mem:settlement-benchmark-job1-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles({"test", "benchmark-job1"})
class SettlementBenchmarkCalculateJobTest {

	@Autowired
	private ApplicationContext context;

	@Autowired
	private SettlementBatchJobLauncher launcher;

	@MockitoBean
	private SettlementCalculationRunLock calculationRunLock;

	@Test
	void benchmarkProfileUsesTheRegularCalculationJob() {
		when(calculationRunLock.runExclusive(any()))
			.thenAnswer(call -> call.<Supplier<JobExecution>>getArgument(0).get());
		assertThat(context.getBeansOfType(Job.class)).containsOnlyKeys("settlementCalculateJob");
		for (String command : new String[] {"aggregate", "transfer"}) {
			assertThatThrownBy(() -> launcher.startRequestedJob(command, "2026-06", UUID.randomUUID()))
				.isInstanceOf(BusinessException.class);
		}

		JobExecution execution = launcher.startRequestedJob("calculate", "2026-06", UUID.randomUUID());

		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(execution.getStepExecutions()).extracting(StepExecution::getStepName)
			.containsExactly(
				"settlementMonthlyPreparationStep", "legacySettlementCalculationStep",
				"settlementPaymentTargetCalculationStep", "settlementRefundTargetCalculationStep"
			);
	}
}
