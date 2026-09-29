package jabaclass.settlement.infrastructure.batch.listener;

import org.springframework.batch.core.listener.ItemProcessListener;

import lombok.RequiredArgsConstructor;

/** Registered on steps with a business ItemProcessor. */
@RequiredArgsConstructor
public class SettlementBatchProcessorTimingListener implements ItemProcessListener<Object, Object> {

	private final SettlementBatchTimingListener chunkTiming;
	private final ThreadLocal<SettlementProcessTiming> processing = new ThreadLocal<>();

	@Override
	public void beforeProcess(Object item) {
		SettlementChunkTiming timing = chunkTiming.activeChunk();
		if (timing != null) {
			processing.set(new SettlementProcessTiming(timing, System.nanoTime()));
		}
	}

	@Override
	public void afterProcess(Object item, Object result) {
		finishProcess();
	}

	@Override
	public void onProcessError(Object item, Exception exception) {
		finishProcess();
	}

	private void finishProcess() {
		SettlementProcessTiming sample = processing.get();
		if (sample != null) {
			processing.remove();
			sample.chunk().recordProcess(sample.startedAt(), System.nanoTime());
		}
	}
}
