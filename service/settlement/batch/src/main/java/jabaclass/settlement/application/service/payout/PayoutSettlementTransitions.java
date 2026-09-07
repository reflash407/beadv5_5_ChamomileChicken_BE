package jabaclass.settlement.application.service.payout;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository;
import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository.LinkedSettlement;
import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository.SettlementUpdate;
import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository.SubmissionItem;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
class PayoutSettlementTransitions {

	private final PayoutSubmissionRepository store;

	void apply(List<SubmissionItem> items, SettlementStatus target, Instant now) {
		apply(items.stream().collect(Collectors.toMap(SubmissionItem::id, SubmissionItem::settlementId)), target, now);
	}

	void applyObserved(List<PayoutItem> items, SettlementStatus target, Instant now) {
		apply(items.stream().collect(Collectors.toMap(PayoutItem::getId, PayoutItem::getSettlementId)), target, now);
	}

	private void apply(Map<UUID, UUID> primaryByOperation, SettlementStatus target, Instant now) {
		if (primaryByOperation.isEmpty()) {
			return;
		}
		List<LinkedSettlement> rows = store.lockLinkedSettlements(List.copyOf(primaryByOperation.keySet()));
		List<SettlementUpdate> updates = rows.stream()
			.filter(row -> row.id().equals(primaryByOperation.get(row.operationId())))
			.map(row -> change(row, target, now))
			.filter(Objects::nonNull)
			.toList();
		store.updateSettlements(updates, now);
	}

	private SettlementUpdate change(LinkedSettlement row, SettlementStatus target, Instant now) {
		SettlementStatus current = row.status();
		if (current == target || current.isTerminal()) {
			return null;
		}
		if (target == SettlementStatus.NEEDS_REVIEW
			&& current != SettlementStatus.PENDING && current != SettlementStatus.UNKNOWN) {
			return null;
		}
		LocalDateTime transferredAt = target == SettlementStatus.COMPLETED
			? LocalDateTime.ofInstant(now, ZoneOffset.UTC)
			: row.transferredAt();
		return new SettlementUpdate(row.id(), target, row.operationId(), transferredAt);
	}
}
