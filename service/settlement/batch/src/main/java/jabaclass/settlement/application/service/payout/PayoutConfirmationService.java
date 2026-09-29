package jabaclass.settlement.application.service.payout;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;

import jabaclass.settlement.domain.model.payout.PayoutObservation;
import jabaclass.settlement.application.port.external.PayoutPort;
import jabaclass.settlement.application.port.external.PayoutPort.Submission;
import jabaclass.settlement.application.port.external.PayoutPort.Submission.Outcome;
import jabaclass.settlement.application.exception.PayoutLookupException;
import jabaclass.settlement.application.port.external.TransferRetryDelayPort;
import jabaclass.settlement.application.service.payout.PayoutLifecycle.Claim;
import jabaclass.settlement.application.service.payout.PayoutObservationService.Result;
import jabaclass.settlement.domain.repository.PayoutRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PayoutConfirmationService {

	private final PayoutRepository store;
	private final PayoutLifecycle lifecycle;
	private final PayoutObservationService observations;
	private final PayoutDispatchService dispatch;
	private final PayoutPages pages;
	private final PayoutPort provider;
	private final PayoutPolicy policy;
	private final TransferRetryDelayPort delay;

	public void recover() {
		provider.requireConfigured();
		Map<LocalDate, List<Claim>> byFirstSendDate = new LinkedHashMap<>();
		for (UUID id : store.recoverableBatchIds(Instant.now(), policy.workLimit())) {
			Claim claim = lifecycle.claimRecovery(id, provider.scope(), Instant.now());
			if (claim != null) {
				LocalDate firstSendDate = policy.businessDate(claim.firstSendStartedAt());
				byFirstSendDate.computeIfAbsent(firstSendDate, date -> new ArrayList<>()).add(claim);
			}
		}

		for (Map.Entry<LocalDate, List<Claim>> entry : byFirstSendDate.entrySet()) {
			LocalDate from = entry.getKey();
			LocalDate to = policy.businessDate(Instant.now());
			List<Claim> claims = entry.getValue();
			Map<String, Claim> byReference = new HashMap<>();
			for (Claim claim : claims) {
				claim.references().forEach(reference -> byReference.put(reference, claim));
			}
			try {
				pages.readAll(from, to, page -> recordMatches(byReference, page.items()));
			} catch (PayoutLookupException e) {
				byFirstSendDate.values().forEach(group -> group.forEach(claim ->
					lifecycle.deferRecovery(claim, e.retryAfter(), Instant.now())));
				return;
			}
			for (Claim claim : claims) {
				Submission resend = dispatch.resend(claim);
				if (resend != null && resend.outcome() == Outcome.RATE_LIMITED) {
					byFirstSendDate.values().forEach(group -> group.forEach(pending ->
						lifecycle.deferRecovery(pending, Duration.ZERO, Instant.now())));
					return;
				}
			}
		}
	}

	private void recordMatches(Map<String, Claim> byReference, List<PayoutObservation> results) {
		Map<Claim, List<PayoutObservation>> matches = new HashMap<>();
		for (PayoutObservation result : results) {
			Claim claim = byReference.get(result.refPayoutId());
			if (claim != null) {
				matches.computeIfAbsent(claim, key -> new ArrayList<>()).add(result);
			}
		}
		matches.forEach((claim, evidence) -> observations.recordRecoveryPage(claim, evidence, Instant.now()));
	}

	public void confirm() {
		for (UUID id : store.dueItemIds(provider.scope(), Instant.now(), policy.workLimit())) {
			String payoutId = lifecycle.reserveCheck(id, provider.scope(), Instant.now());
			if (payoutId == null) {
				continue;
			}
			try {
				delay.pause(policy.lookupInterval());
				PayoutObservation result = provider.get(payoutId);
				if (!payoutId.equals(result.id()) || observations.observe(provider.scope(), result, Instant.now()) == Result.UNMATCHED) {
					lifecycle.deferCheck(id, Duration.ZERO, Instant.now());
				}
			} catch (PayoutLookupException e) {
				lifecycle.deferCheck(id, e.retryAfter(), Instant.now());
				return;
			}
		}
	}
}
