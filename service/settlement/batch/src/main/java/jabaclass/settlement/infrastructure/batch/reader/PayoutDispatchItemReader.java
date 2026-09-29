package jabaclass.settlement.infrastructure.batch.reader;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;

import jabaclass.settlement.application.port.external.PayoutPort;
import jabaclass.settlement.application.service.payout.PayoutPolicy;
import jabaclass.settlement.application.service.payout.PayoutPreparationService;
import jabaclass.settlement.application.service.payout.PayoutSubmissionCircuit;
import jabaclass.settlement.domain.repository.PayoutPreparationRepository;
import jabaclass.settlement.domain.repository.PayoutSubmissionPauseRepository.Pause;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class PayoutDispatchItemReader implements ItemStreamReader<UUID>, StepExecutionListener {

	public static final String DEFERRED = "PAYOUT_DEFERRED";
	public static final String RESUME_AT = "payoutResumeAt";

	private final String month;
	private final PayoutPreparationRepository store;
	private final PayoutPreparationService preparation;
	private final PayoutPort provider;
	private final PayoutPolicy policy;
	private final PayoutCandidateItemReader candidates;
	private final PayoutSubmissionCircuit circuit;

	private boolean started;
	private UUID lastPreparedId;
	private boolean preparedExhausted;
	private boolean candidatesOpen;
	private boolean candidatesExhausted;
	private boolean stopped;
	private boolean deferredByCircuit;

	public PayoutDispatchItemReader(
		String month, PayoutPreparationRepository store, PayoutPreparationService preparation,
		PayoutPort provider, PayoutPolicy policy, PayoutCandidateItemReader candidates, PayoutSubmissionCircuit circuit
	) {
		this.month = month;
		this.store = store;
		this.preparation = preparation;
		this.provider = provider;
		this.policy = policy;
		this.candidates = candidates;
		this.circuit = circuit;
	}

	@Override
	public UUID read() throws Exception {
		long started = System.nanoTime();
		ReadTiming timing = new ReadTiming();
		UUID batchId = readNextBatch(timing);
		long ready = System.nanoTime();
		log.debug("[PAYOUT_READ] elapsedNs={} found={} batchId={} startedNs={} readyNs={} cursorNs={} prepareNs={} candidates={}",
			ready - started, batchId != null, batchId, started, ready, timing.cursorNs, timing.prepareNs, timing.candidates);
		return batchId;
	}

	private UUID readNextBatch(ReadTiming timing) throws Exception {
		if (stopped) {
			return null;
		}

		if (!started) {
			provider.requireConfigured();
			started = true;
		}

		Pause pause = circuit.pause(provider.scope());
		if (pause != null && pause.nextCheckAt().isAfter(Instant.now())) {
			deferReading();
			return null;
		}
		UUID batchId = readEligibleBatch(timing);
		if (batchId != null && pause != null) {
			deferReading();
		}
		return batchId;
	}

	private UUID readEligibleBatch(ReadTiming timing) throws Exception {
		if (!preparedExhausted) {
			UUID id = store.nextPreparedBatchId(month, lastPreparedId, Instant.now());
			if (id != null) {
				lastPreparedId = id;
				return id;
			}
			preparedExhausted = true;
		}

		while (!candidatesExhausted) {
			long started = System.nanoTime();
			List<UUID> candidateIds = readCandidateIds();
			timing.cursorNs += System.nanoTime() - started;
			timing.candidates += candidateIds.size();
			if (!candidateIds.isEmpty()) {
				started = System.nanoTime();
				UUID batchId = preparation.prepare(month, policy.businessDate(Instant.now()), provider.scope(), candidateIds);
				timing.prepareNs += System.nanoTime() - started;
				if (batchId != null) {
					return batchId;
				}
			}
		}
		return null;
	}

	private List<UUID> readCandidateIds() throws Exception {
		if (!candidatesOpen) {
			candidatesOpen = true;
			candidates.open(new ExecutionContext());
		}
		int limit = provider.requestLimit();
		List<UUID> ids = new ArrayList<>(limit);
		while (ids.size() < limit) {
			UUID id = candidates.read();
			if (id == null) {
				candidatesExhausted = true;
				close();
				break;
			}
			ids.add(id);
		}
		return ids;
	}

	@Override
	public void close() {
		if (candidatesOpen) {
			candidatesOpen = false;
			candidates.close();
		}
	}

	public void stopReading() {
		stopped = true;
	}

	private void deferReading() {
		deferredByCircuit = true;
		stopReading();
	}

	@Override
	public ExitStatus afterStep(StepExecution step) {
		if (!started || !ExitStatus.COMPLETED.getExitCode().equals(step.getExitStatus().getExitCode())) {
			return null;
		}
		Pause pause = circuit.pause(provider.scope());
		Instant now = Instant.now();
		Instant resumeAt = pause == null ? now : pause.nextCheckAt();
		if (!deferredByCircuit && !resumeAt.isAfter(now)) {
			return null;
		}
		step.getJobExecution().getExecutionContext().putString(RESUME_AT, resumeAt.toString());
		return new ExitStatus(DEFERRED, "resumeAt=" + resumeAt);
	}

	private static final class ReadTiming {
		private long cursorNs;
		private long prepareNs;
		private int candidates;
	}
}
