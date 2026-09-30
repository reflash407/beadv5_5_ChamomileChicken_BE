package jabaclass.settlement.infrastructure.batch.listener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.settlement.infrastructure.batch.dto.SettlementBatchRunResult;
import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher;
import jabaclass.settlement.infrastructure.batch.lock.SettlementBatchLockManager;

@ExtendWith(OutputCaptureExtension.class)
class SettlementJobExecutionListenerTest {

	private static final String RUN_ID = "12345678-90ab-cdef-1234-567890abcdef";

	@ParameterizedTest
	@EnumSource(value = BatchStatus.class, names = {"COMPLETED", "FAILED"})
	void correlatesStartAndTerminalLogsWithTheBatchResult(BatchStatus status, CapturedOutput output) {
		JobExecution execution = new JobExecution(1024, new JobInstance(1, "settlementTossPayoutJob"),
			new JobParametersBuilder()
				.addString(SettlementBatchJobLauncher.RUN_ID_PARAMETER_NAME, RUN_ID)
				.addString(SettlementBatchJobLauncher.SETTLEMENT_MONTH_PARAMETER_NAME, "2026-09")
				.toJobParameters());
		SettlementJobExecutionListener listener =
			new SettlementJobExecutionListener(mock(SettlementBatchLockManager.class));

		listener.beforeJob(execution);
		execution.setStatus(status);
		listener.afterJob(execution);

		String marker = "[SETTLEMENT_BATCH] runId=" + RUN_ID + " job=settlementTossPayoutJob month=2026-09";
		assertThat(output.getAll())
			.contains(marker + " status=STARTED jobExecutionId=1024")
			.contains(marker + " status=" + status + " elapsedMs=null jobExecutionId=1024");
		var result = new ObjectMapper().valueToTree(SettlementBatchRunResult.from(execution));
		assertThat(result.path("runId").asText()).isEqualTo(RUN_ID);
		assertThat(result.path("jobExecutionId").asLong()).isEqualTo(1024);
		assertThat(result.path("status").asText()).isEqualTo(status.name());
	}
}
