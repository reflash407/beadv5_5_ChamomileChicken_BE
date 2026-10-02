package jabaclass.settlement.application.service.payout;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.application.port.external.PayoutPort;
import jabaclass.settlement.application.port.external.PayoutPort.Instruction;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.payout.PayoutBatch;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.payout.PayoutStatusChange;
import jabaclass.settlement.domain.model.payout.PayoutStatusChange.Source;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.PayoutPreparationRepository;
import jabaclass.settlement.domain.repository.PayoutPreparationRepository.Candidate;
import jabaclass.settlement.domain.repository.PayoutPreparationRepository.LatestAttempt;
import jabaclass.settlement.domain.repository.PayoutPreparationRepository.SettlementAssignment;
import jabaclass.settlement.domain.repository.PayoutStatusHistory;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PayoutPreparationService {

	private final PayoutPreparationRepository store;
	private final PayoutPort provider;
	private final PayoutStatusHistory history;

	@Transactional
	public UUID prepare(String month, LocalDate date, String providerScope, List<UUID> settlementIds) {
		if (settlementIds.isEmpty()) {
			return null;
		}
		List<Candidate> candidates = store.lockCandidates(month, settlementIds);
		if (candidates.isEmpty()) {
			return null;
		}

		Map<UUID, LatestAttempt> latest = store.latestAttempts(candidates.stream().map(Candidate::settlementId).toList());
		List<PreparedPayout> prepared = new ArrayList<>();
		for (Candidate candidate : candidates) {
			LatestAttempt previous = latest.get(candidate.settlementId());
			BigDecimal amount = previous == null ? candidate.payoutAmount() : previous.amount();
			if (amount.signum() > 0 && canPrepare(previous)) {
				Instruction instruction = new Instruction(UUID.randomUUID(), candidate.destination(), amount, "KRW", "월정산");
				prepared.add(new PreparedPayout(candidate.settlementId(), previous, instruction));
			}
		}
		return prepared.isEmpty() ? null : save(month, date, providerScope, prepared);
	}

	private boolean canPrepare(LatestAttempt previous) {
		return previous == null || (previous.retryApproved() && previous.itemStatus().allowsRetry()
			&& previous.batchStatus() != PayoutBatch.Status.NEEDS_REVIEW);
	}

	private UUID save(String month, LocalDate date, String providerScope, List<PreparedPayout> prepared) {
		String payload = provider.encodeRequest(prepared.stream().map(PreparedPayout::instruction).toList());
		PayoutBatch batch = new PayoutBatch(month, date, providerScope, payload);
		List<PayoutItem> items = new ArrayList<>();
		List<UUID> approvals = new ArrayList<>();
		List<SettlementAssignment> assignments = new ArrayList<>();

		for (PreparedPayout payout : prepared) {
			LatestAttempt previous = payout.previous();
			Instruction request = payout.instruction();
			PayoutItem item = new PayoutItem(batch.getId(), payout.settlementId(), request.reference(),
				request.destination(), request.amount(), request.currency(), date,
				previous == null ? null : previous.itemId(), previous == null ? 1 : previous.attemptNo() + 1);
			items.add(item);
			assignments.add(new SettlementAssignment(payout.settlementId(), item.getId()));
			if (previous != null) {
				approvals.add(previous.itemId());
			}
		}

		Instant now = Instant.now();
		store.savePrepared(batch, items);
		if (store.consumeRetryApprovals(approvals) != approvals.size()
			|| store.updateSettlements(assignments, SettlementStatus.CREATED, SettlementStatus.PENDING,
				LocalDateTime.ofInstant(now, ZoneOffset.UTC)) != assignments.size()) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_TRANSFER_NOT_ALLOWED, "payoutBatchId=" + batch.getId());
		}
		history.recordAll(items.stream().map(item -> new PayoutStatusChange(
			item.getId(), null, item.getStatus(),
			item.getRetryOfItemId() == null ? Source.PREPARED : Source.RETRY_PREPARED, null, null, now)).toList());
		return batch.getId();
	}

	private record PreparedPayout(UUID settlementId, LatestAttempt previous, Instruction instruction) {
	}
}
