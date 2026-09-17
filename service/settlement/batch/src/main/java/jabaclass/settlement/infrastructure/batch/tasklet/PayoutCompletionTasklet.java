package jabaclass.settlement.infrastructure.batch.tasklet;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Future;

import org.springframework.batch.core.job.JobInterruptedException;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.StepContribution;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.ItemReader;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import jabaclass.settlement.application.exception.SettlementBatchErrorCode;
import jabaclass.settlement.application.service.payout.PayoutDispatchService.DispatchResult;
import jabaclass.settlement.common.error.BusinessException;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class PayoutCompletionTasklet implements Tasklet {

	private final ItemReader<UUID> reader;
	private final ItemProcessor<UUID, DispatchResult> processor;
	private final ItemWriter<DispatchResult> writer;
	private final ThreadPoolTaskExecutor executor;

	@Override
	public RepeatStatus execute(StepContribution contribution, ChunkContext context) throws Exception {
		ExecutorCompletionService<DispatchResult> completion = new ExecutorCompletionService<>(executor);
		Set<Future<DispatchResult>> pending = new HashSet<>();
		boolean exhausted = false;
		try {
			while (!exhausted || !pending.isEmpty()) {
				checkStopped(context);
				while (!exhausted && pending.size() < executor.getCorePoolSize()) {
					UUID id = reader.read();
					exhausted = id == null;
					if (!exhausted) {
						pending.add(completion.submit(() -> processor.process(id)));
						contribution.incrementReadCount();
					}
				}
				if (!pending.isEmpty()) {
					Future<DispatchResult> completed = completion.take();
					pending.remove(completed);
					DispatchResult result = completed.get();
					if (result != null) {
						writer.write(new Chunk<>(result));
						contribution.incrementWriteCount(1);
					} else {
						contribution.incrementFilterCount(1);
					}
				}
			}
			return RepeatStatus.FINISHED;
		} catch (ExecutionException exception) {
			Throwable cause = exception.getCause();
			if (cause instanceof BusinessException businessException) {
				throw businessException;
			}
			throw new BusinessException(SettlementBatchErrorCode.SETTLEMENT_TRANSFER_FAILED, cause);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new JobInterruptedException("지급 응답 대기가 중단되었습니다.");
		} finally {
			awaitSubmittedTasks(pending);
		}
	}

	private void checkStopped(ChunkContext context) throws JobInterruptedException {
		if (Thread.currentThread().isInterrupted() || context.getStepContext().getStepExecution().isTerminateOnly()) {
			throw new JobInterruptedException("지급 배치 중단이 요청되었습니다.");
		}
	}

	private void awaitSubmittedTasks(Set<Future<DispatchResult>> pending) {
		// A submitted POST can still be accepted. Leave its SENDING record for recovery.
		boolean interrupted = Thread.interrupted();
		try {
			for (Future<DispatchResult> task : pending) {
				while (true) {
					try {
						task.get();
						break;
					} catch (ExecutionException | CancellationException exception) {
						break;
					} catch (InterruptedException exception) {
						interrupted = true;
					}
				}
			}
		} finally {
			if (interrupted) {
				Thread.currentThread().interrupt();
			}
		}
	}
}
