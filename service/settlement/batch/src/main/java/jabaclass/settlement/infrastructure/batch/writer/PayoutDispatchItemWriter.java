package jabaclass.settlement.infrastructure.batch.writer;

import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;

import jabaclass.settlement.application.port.external.PayoutPort.Submission.Outcome;
import jabaclass.settlement.application.service.payout.PayoutDispatchService;
import jabaclass.settlement.application.service.payout.PayoutDispatchService.DispatchResult;
import jabaclass.settlement.infrastructure.batch.reader.PayoutDispatchItemReader;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RequiredArgsConstructor
public class PayoutDispatchItemWriter implements ItemWriter<DispatchResult> {

	private final PayoutDispatchService dispatch;
	private final PayoutDispatchItemReader reader;

	@Override
	public void write(Chunk<? extends DispatchResult> chunk) {
		for (DispatchResult result : chunk) {
			long started = System.nanoTime();
			dispatch.saveResult(result);
			long committed = System.nanoTime();
			log.debug("[PAYOUT_WRITER] batchId={} waitNs={} writeNs={} committedNs={} outcome={}",
				result.claim().id(), started - result.completedNs(), committed - started, committed,
				result.submission().outcome());
			if (result.submission().outcome() == Outcome.RATE_LIMITED) {
				reader.stopReading();
			}
		}
	}
}
