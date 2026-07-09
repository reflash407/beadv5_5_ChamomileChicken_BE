package jabaclass.settlement.infrastructure.batch.listener;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;

import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.listener.ItemReadListener;
import org.springframework.batch.core.listener.ItemWriteListener;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.scope.context.StepContext;
import org.springframework.batch.core.scope.context.StepSynchronizationManager;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher;
import lombok.extern.slf4j.Slf4j;

/** Measures item callbacks and records the result after the chunk transaction finishes. */
@Slf4j
@Component
public class SettlementBatchTimingListener implements StepExecutionListener, ItemReadListener<Object>,
	ItemWriteListener<Object> {

	private static final String TIMING_KEY = SettlementBatchTimingListener.class.getName();

	private final boolean enabled;

	public SettlementBatchTimingListener(@Value("${settlement.batch.timing.enabled:false}") boolean enabled) {
		this.enabled = enabled;
	}

	@Override
	public void beforeRead() {
		if (!enabled || !TransactionSynchronizationManager.isSynchronizationActive()) {
			return;
		}
		StepContext context = StepSynchronizationManager.getContext();
		if (context == null) {
			return;
		}
		SettlementChunkTiming timing = (SettlementChunkTiming)context.getAttribute(TIMING_KEY);
		if (timing == null) {
			timing = startChunk(context);
		}
		timing.readStartedAt = System.nanoTime();
	}

	private SettlementChunkTiming startChunk(StepContext context) {
		StepExecution step = context.getStepExecution();
		long chunkNumber = step.getCommitCount() + step.getRollbackCount() + 1;
		if (chunkNumber == 1 && step.getStartTime() != null) {
			log.info(
				"[SETTLEMENT_READER_START] runId={} step={} beforeFirstReadMs={}",
				runId(step),
				step.getStepName(),
				Duration.between(step.getStartTime(), LocalDateTime.now()).toMillis()
			);
		}
		SettlementChunkTiming timing = new SettlementChunkTiming();
		context.setAttribute(TIMING_KEY, timing);
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCompletion(int status) {
				context.removeAttribute(TIMING_KEY);
				if (timing.readCount > 0 || status != STATUS_COMMITTED) {
					logChunk(
						step,
						chunkNumber,
						timing,
						status
					);
				}
			}
		});
		return timing;
	}

	@Override
	public void afterRead(Object item) {
		SettlementChunkTiming timing = activeChunk();
		if (timing != null) {
			timing.readNanos += System.nanoTime() - timing.readStartedAt;
			timing.readCount++;
		}
	}

	@Override
	public void onReadError(Exception exception) {
		SettlementChunkTiming timing = activeChunk();
		if (timing != null) {
			timing.readNanos += System.nanoTime() - timing.readStartedAt;
		}
	}

	@Override
	public void beforeWrite(Chunk<?> items) {
		SettlementChunkTiming timing = activeChunk();
		if (timing != null) {
			timing.writeStartedAt = System.nanoTime();
		}
	}

	@Override
	public void afterWrite(Chunk<?> items) {
		SettlementChunkTiming timing = activeChunk();
		if (timing != null) {
			timing.writeNanos += System.nanoTime() - timing.writeStartedAt;
			timing.writeCount += items.size();
		}
	}

	@Override
	public void onWriteError(Exception exception, Chunk<?> items) {
		SettlementChunkTiming timing = activeChunk();
		if (timing != null) {
			timing.writeNanos += System.nanoTime() - timing.writeStartedAt;
		}
	}

	@Override
	public ExitStatus afterStep(StepExecution step) {
		if (enabled && step.getStartTime() != null) {
			LocalDateTime end = step.getEndTime() == null ? LocalDateTime.now() : step.getEndTime();
			log.info(
				"[SETTLEMENT_STEP] runId={} job={} month={} step={} status={} elapsedMs={} "
					+ "readCount={} writeCount={} filterCount={} commits={} rollbacks={}",
				runId(step),
				step.getJobExecution().getJobInstance().getJobName(),
				month(step),
				step.getStepName(),
				step.getStatus(),
				Duration.between(step.getStartTime(), end).toMillis(),
				step.getReadCount(),
				step.getWriteCount(),
				step.getFilterCount(),
				step.getCommitCount(),
				step.getRollbackCount()
			);
		}
		return null;
	}

	SettlementChunkTiming activeChunk() {
		if (!enabled) {
			return null;
		}
		StepContext context = StepSynchronizationManager.getContext();
		return context == null ? null : (SettlementChunkTiming)context.getAttribute(TIMING_KEY);
	}

	private void logChunk(
		StepExecution step,
		long chunkNumber,
		SettlementChunkTiming timing,
		int status
	) {
		String outcome = switch (status) {
			case TransactionSynchronization.STATUS_COMMITTED -> "COMMITTED";
			case TransactionSynchronization.STATUS_ROLLED_BACK -> "ROLLED_BACK";
			default -> "UNKNOWN";
		};
		log.info(
			"[SETTLEMENT_CHUNK] runId={} job={} month={} step={} chunk={} outcome={} readCount={} "
				+ "writeCount={} processCalls={} readMs={} processWorkMs={} processWallMs={} writeMs={} chunkMs={}",
			runId(step),
			step.getJobExecution().getJobInstance().getJobName(),
			month(step),
			step.getStepName(),
			chunkNumber,
			outcome,
			timing.readCount,
			timing.writeCount,
			timing.processCalls.sum(),
			milliseconds(timing.readNanos),
			milliseconds(timing.processNanos.sum()),
			milliseconds(timing.processWallNanos()),
			milliseconds(timing.writeNanos),
			milliseconds(System.nanoTime() - timing.startedAt)
		);
	}

	private String runId(StepExecution step) {
		return step.getJobParameters().getString(SettlementBatchJobLauncher.RUN_ID_PARAMETER_NAME);
	}

	private String month(StepExecution step) {
		return step.getJobParameters().getString(SettlementBatchJobLauncher.SETTLEMENT_MONTH_PARAMETER_NAME);
	}

	private double milliseconds(long nanos) {
		return TimeUnit.NANOSECONDS.toMicros(nanos) / 1_000.0;
	}
}
