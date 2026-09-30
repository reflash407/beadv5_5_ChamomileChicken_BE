package jabaclass.settlement.infrastructure.batch.listener;

import java.time.Duration;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.stereotype.Component;

import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher;
import jabaclass.settlement.infrastructure.batch.lock.SettlementBatchLockManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
public class SettlementJobExecutionListener implements JobExecutionListener {

	private final SettlementBatchLockManager settlementBatchLockManager;

	@Override
	public void beforeJob(JobExecution jobExecution) {
		log.info(
			"[SETTLEMENT_BATCH] runId={} job={} month={} status=STARTED jobExecutionId={}",
			runId(jobExecution),
			jobExecution.getJobInstance().getJobName(),
			jobExecution.getJobParameters().getString(SettlementBatchJobLauncher.SETTLEMENT_MONTH_PARAMETER_NAME),
			jobExecution.getId()
		);
	}

	@Override
	public void afterJob(JobExecution jobExecution) {
		try {
			Long elapsedMs = jobExecution.getStartTime() == null || jobExecution.getEndTime() == null
				? null : Duration.between(jobExecution.getStartTime(), jobExecution.getEndTime()).toMillis();
			String month = jobExecution.getJobParameters().getString(
				SettlementBatchJobLauncher.SETTLEMENT_MONTH_PARAMETER_NAME);
			if (jobExecution.getStatus() == BatchStatus.COMPLETED) {
				log.info(
					"[SETTLEMENT_BATCH] runId={} job={} month={} status=COMPLETED elapsedMs={} jobExecutionId={}",
					runId(jobExecution),
					jobExecution.getJobInstance().getJobName(),
					month,
					elapsedMs,
					jobExecution.getId()
				);
				return;
			}

			log.error(
				"[SETTLEMENT_BATCH] runId={} job={} month={} status={} elapsedMs={} jobExecutionId={} exitDescription={}",
				runId(jobExecution),
				jobExecution.getJobInstance().getJobName(),
				month,
				jobExecution.getStatus(),
				elapsedMs,
				jobExecution.getId(),
				jobExecution.getExitStatus().getExitDescription()
			);
		} finally {
			releaseBatchLock(jobExecution);
		}
	}

	private String runId(JobExecution execution) {
		return execution.getJobParameters().getString(SettlementBatchJobLauncher.RUN_ID_PARAMETER_NAME);
	}

	private void releaseBatchLock(JobExecution jobExecution) {
		String lockKey = jobExecution.getJobParameters()
			.getString(SettlementBatchJobLauncher.LOCK_KEY_PARAMETER_NAME);

		settlementBatchLockManager.release(lockKey);
	}
}
