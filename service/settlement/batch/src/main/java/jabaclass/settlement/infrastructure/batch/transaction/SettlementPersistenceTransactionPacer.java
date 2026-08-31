package jabaclass.settlement.infrastructure.batch.transaction;

import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

import org.springframework.batch.core.scope.context.StepContext;
import org.springframework.batch.core.scope.context.StepSynchronizationManager;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class SettlementPersistenceTransactionPacer implements PlatformTransactionManager {

	private static final String LAST_START_NANOS = SettlementPersistenceTransactionPacer.class.getName();

	private final PlatformTransactionManager delegate;
	private final long chunkIntervalNanos;
	private final LongSupplier nanoTime;
	private final LongConsumer sleepNanos;

	public SettlementPersistenceTransactionPacer(
		PlatformTransactionManager delegate, int chunkSize, int rowsPerSecond
	) {
		this(delegate, chunkSize, rowsPerSecond, System::nanoTime, SettlementPersistenceTransactionPacer::sleep);
	}

	SettlementPersistenceTransactionPacer(
		PlatformTransactionManager delegate, int chunkSize, int rowsPerSecond,
		LongSupplier nanoTime, LongConsumer sleepNanos
	) {
		if (chunkSize <= 0 || rowsPerSecond <= 0) {
			throw new IllegalArgumentException("정산 저장 청크 크기와 초당 저장 건수는 양수여야 합니다.");
		}
		this.delegate = delegate;
		this.chunkIntervalNanos = Math.ceilDiv(TimeUnit.SECONDS.toNanos(1) * chunkSize, rowsPerSecond);
		this.nanoTime = nanoTime;
		this.sleepNanos = sleepNanos;
	}

	@Override
	public TransactionStatus getTransaction(TransactionDefinition definition) {
		StepContext context = StepSynchronizationManager.getContext();
		if (context == null || TransactionSynchronizationManager.isSynchronizationActive()
			|| TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new CannotCreateTransactionException("정산 저장 제한은 독립된 배치 청크 트랜잭션에 적용해야 합니다.");
		}

		Long lastStart = (Long)context.getAttribute(LAST_START_NANOS);
		if (lastStart != null) {
			long remaining = chunkIntervalNanos - (nanoTime.getAsLong() - lastStart);
			if (remaining > 0) {
				sleepNanos.accept(remaining);
			}
		}
		// Reset from this start so slow chunks never accumulate a rate allowance.
		context.setAttribute(LAST_START_NANOS, nanoTime.getAsLong());
		return delegate.getTransaction(definition);
	}

	@Override
	public void commit(TransactionStatus status) {
		delegate.commit(status);
	}

	@Override
	public void rollback(TransactionStatus status) {
		delegate.rollback(status);
	}

	private static void sleep(long nanos) {
		try {
			TimeUnit.NANOSECONDS.sleep(nanos);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new CannotCreateTransactionException("다음 정산 저장 청크를 기다리는 중 배치가 중단됐습니다.", exception);
		}
	}
}
