package jabaclass.settlement.application.service.payout;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository.ReceiptUpdate;
import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository.SubmissionItem;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.payout.PayoutItem.Status;
import jabaclass.settlement.domain.model.payout.PayoutObservation;

record PayoutReceiptPlan(
	List<ReceiptUpdate> receipts, Map<Instant, List<UUID>> deferredChecks, List<PayoutObservation> conflicts,
	boolean allKnown
) {

	static PayoutReceiptPlan prepare(List<SubmissionItem> items, List<PayoutObservation> responses,
		Instant checkAt, Instant confirmAt
	) {
		Map<String, SubmissionItem> byReference = items.stream()
			.collect(Collectors.toMap(SubmissionItem::reference, Function.identity()));
		if (!matches(responses, byReference)) {
			return null;
		}

		List<ReceiptUpdate> receipts = new ArrayList<>(items.size());
		Map<Instant, List<UUID>> deferred = new HashMap<>();
		List<PayoutObservation> conflicts = new ArrayList<>();
		long known = items.stream().filter(item -> item.providerId() != null).count();
		for (PayoutObservation response : responses) {
			SubmissionItem item = byReference.get(response.refPayoutId());
			if (item.status() == Status.NOT_ACCEPTED) {
				conflicts.add(response);
			} else if (!item.status().isTerminal()) {
				ReceiptUpdate receipt = receipt(item, response, checkAt, confirmAt);
				if (item.status() == Status.PROCESSING && receipt.status() == Status.ACCEPTED) {
					deferred.computeIfAbsent(receipt.checkAt(), time -> new ArrayList<>()).add(item.id());
				} else {
					receipts.add(receipt);
					if (item.providerId() == null) {
						known++;
					}
				}
			}
		}
		return new PayoutReceiptPlan(receipts, deferred, conflicts, known == items.size());
	}

	private static ReceiptUpdate receipt(SubmissionItem item, PayoutObservation response, Instant checkAt,
		Instant confirmAt
	) {
		if (response.status().isTerminal()) {
			// A terminal POST response is recorded as an acceptance until the provider confirms it.
			return new ReceiptUpdate(item.id(), item.status(), Status.ACCEPTED, response.id(), response.providerStatus(),
				response.payoutDate(), null, confirmAt);
		}
		return new ReceiptUpdate(item.id(), item.status(), response.status(), response.id(), response.providerStatus(),
			response.payoutDate(), response.errorCode(), checkAt);
	}

	private static boolean matches(List<PayoutObservation> responses, Map<String, SubmissionItem> byReference) {
		Set<String> references = new HashSet<>();
		Set<String> providerIds = new HashSet<>();
		return responses.size() == byReference.size() && responses.stream().allMatch(response -> {
			SubmissionItem item = byReference.get(response.refPayoutId());
			return item != null && response.hasRequiredEvidence() && references.add(response.refPayoutId())
				&& providerIds.add(response.id()) && PayoutItem.matchesRequest(response, item.providerId(),
					item.reference(), item.destination(), item.amount(), item.currency());
		});
	}
}
