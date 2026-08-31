package jabaclass.settlement.infrastructure.batch.listener;

import java.util.UUID;

import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;

import jabaclass.settlement.domain.repository.SettlementAggregationBuffer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RequiredArgsConstructor
public class SettlementRedisBufferListener implements JobExecutionListener {

	private static final String RUN_KEY = "settlementRedisRunKey";
	private final SettlementAggregationBuffer buffer;

	@Override
	public void beforeJob(JobExecution execution) {
		String runKey = UUID.randomUUID().toString();
		execution.getExecutionContext().putString(RUN_KEY, runKey);
		buffer.open(runKey);
	}

	@Override
	public void afterJob(JobExecution execution) {
		String runKey = execution.getExecutionContext().getString(RUN_KEY, "");
		if (!runKey.isEmpty()) {
			try {
				buffer.close(runKey);
			} catch (RuntimeException e) {
				log.warn("Redis 정산 임시 키 삭제 실패. runKey={}", runKey, e);
			}
		}
	}
}
