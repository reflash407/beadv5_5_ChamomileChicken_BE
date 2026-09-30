package jabaclass.settlement.infrastructure.batch.dto;

import java.time.Duration;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;

import com.fasterxml.jackson.annotation.JsonInclude;

import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher;
import jabaclass.settlement.infrastructure.batch.reader.PayoutDispatchItemReader;

public record SettlementBatchRunResult(
	String runId,
	Long jobExecutionId,
	String job,
	String settlementMonth,
	BatchStatus status,
	Long elapsedMs,
	String exitCode,
	@JsonInclude(JsonInclude.Include.NON_NULL) String payoutResumeAt
) {

	public static SettlementBatchRunResult from(JobExecution execution) {
		Long elapsedMs = execution.getStartTime() == null || execution.getEndTime() == null
			? null : Duration.between(execution.getStartTime(), execution.getEndTime()).toMillis();
		return new SettlementBatchRunResult(
			execution.getJobParameters().getString(SettlementBatchJobLauncher.RUN_ID_PARAMETER_NAME),
			execution.getId(),
			execution.getJobInstance().getJobName(),
			execution.getJobParameters().getString(SettlementBatchJobLauncher.SETTLEMENT_MONTH_PARAMETER_NAME),
			execution.getStatus(),
			elapsedMs,
			execution.getExitStatus().getExitCode(),
			execution.getExecutionContext().getString(PayoutDispatchItemReader.RESUME_AT, null)
		);
	}
}
