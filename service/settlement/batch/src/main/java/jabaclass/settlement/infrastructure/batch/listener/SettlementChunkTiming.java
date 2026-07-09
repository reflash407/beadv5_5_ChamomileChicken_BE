package jabaclass.settlement.infrastructure.batch.listener;

import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

final class SettlementChunkTiming {

	final long startedAt = System.nanoTime();
	final LongAdder processCalls = new LongAdder();
	final LongAdder processNanos = new LongAdder();
	final LongAccumulator firstProcessAt = new LongAccumulator(Long::min, Long.MAX_VALUE);
	final LongAccumulator lastProcessAt = new LongAccumulator(Long::max, Long.MIN_VALUE);
	long readStartedAt;
	long writeStartedAt;
	long readNanos;
	long writeNanos;
	int readCount;
	int writeCount;

	void recordProcess(long start, long end) {
		firstProcessAt.accumulate(start);
		lastProcessAt.accumulate(end);
		processNanos.add(end - start);
		processCalls.increment();
	}

	long processWallNanos() {
		return processCalls.sum() == 0 ? 0 : lastProcessAt.get() - firstProcessAt.get();
	}
}
