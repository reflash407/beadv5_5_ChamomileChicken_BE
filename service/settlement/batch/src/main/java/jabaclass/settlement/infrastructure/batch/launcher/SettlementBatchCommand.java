package jabaclass.settlement.infrastructure.batch.launcher;

import java.time.YearMonth;
import java.time.ZoneId;
import java.util.UUID;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.settlement.infrastructure.batch.dto.SettlementBatchRunResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
public class SettlementBatchCommand {

	private final SettlementBatchJobLauncher launcher;
	private final ObjectMapper objectMapper;

	@Value("${settlement.batch.job:}")
	private String job;

	@Value("${settlement.batch.month:}")
	private String month;

	@Value("${settlement.batch.run-id:}")
	private String runId;

	@Value("${settlement.batch.business-date:}")
	private String businessDate;

	@Value("${settlement.batch.input-cutoff-at:}")
	private String inputCutoffAt;

	@Value("${settlement.batch.created-from:}")
	private String createdFrom;

	@Value("${settlement.batch.source-run-id:}")
	private String sourceRunId;

	@Value("${settlement.batch.reason:}")
	private String reason;

	public int run() {
		String executionMonth = month;
		if ("transfer-reconcile".equals(job) && month.isBlank()) {
			executionMonth = YearMonth.now(ZoneId.of("Asia/Seoul")).toString();
		}
		if (job.isBlank() || executionMonth.isBlank()) {
			log.error("정산 배치에 --settlement.batch.job과 --settlement.batch.month가 필요합니다.");
			return 1;
		}
		String executionRunId = runId.isBlank() ? UUID.randomUUID().toString() : runId;
		try {
			UUID executionId = UUID.fromString(executionRunId);
			JobExecution execution = launcher.startRequestedJob(job, executionMonth, executionId,
				new SettlementBatchJobLauncher.Options(businessDate, inputCutoffAt, createdFrom, sourceRunId, reason));
			System.out.printf("[SETTLEMENT_BATCH_RESULT] %s%n", objectMapper.writeValueAsString(
				SettlementBatchRunResult.from(execution)));
			return execution.getStatus() == BatchStatus.COMPLETED ? 0 : 1;
		} catch (Exception e) {
			log.error(
				"정산 배치 실행 실패. job={} month={} runId={}",
				job,
				executionMonth,
				executionRunId,
				e
			);
			return 1;
		}
	}
}
