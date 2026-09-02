package jabaclass.tosspayoutmock.application.service.payout;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.payout.contract.PayoutEnvelope;
import jabaclass.payout.contract.PayoutError;
import jabaclass.payout.contract.PayoutPage;
import jabaclass.payout.contract.PayoutRequest;
import jabaclass.payout.contract.PayoutResponse;
import jabaclass.tosspayoutmock.domain.model.payout.MockPayout;
import jabaclass.tosspayoutmock.domain.model.payout.MockPayoutSubmission;
import jabaclass.tosspayoutmock.infrastructure.config.MockTossPayoutProperties;
import jabaclass.tosspayoutmock.infrastructure.config.MockTossPayoutProperties.Scenario;
import jabaclass.tosspayoutmock.infrastructure.persistence.MockTossPayoutStore;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.ObjectMapper;

@Service
@Profile("!payout-benchmark")
@RequiredArgsConstructor
public class MockTossPayoutService {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final BigDecimal LIMIT = new BigDecimal("1000000000");

	private final MockTossPayoutStore store;
	private final MockTossPayoutProperties properties;
	private final ObjectMapper json;

	@Transactional
	public Reply submit(String key, String payload, List<PayoutRequest> requests) {
		MockPayoutSubmission existing = store.submission(key);
		if (existing != null) {
			return replay(existing, payload);
		}
		Instant now = Instant.now();
		LocalDate today = now.atZone(SEOUL).toLocalDate();
		String error = validate(requests, today);
		if (error == null && store.referencesExist(requests.stream().map(PayoutRequest::refPayoutId).toList())) {
			error = "DUPLICATE_PAYOUT_REQUEST";
		}
		Reply response;
		List<MockPayout> payouts = new ArrayList<>();
		if (error != null) {
			response = error(400, error);
		} else {
			for (PayoutRequest request : requests) {
				LocalDate date = request.payoutDate() == null ? today : request.payoutDate();
				boolean fail = properties.getScenario() == Scenario.FAIL_ONE && payouts.isEmpty();
				Instant schedule = date.isAfter(today) ? date.atTime(9, 0).atZone(SEOUL).toInstant() : now;
				payouts.add(new MockPayout(request, date, fail, now, schedule.plusMillis(properties.getProcessingDelayMs())));
			}
			List<PayoutResponse> items = payouts.stream().map(MockPayout::response).toList();
			response = new Reply(200, json.writeValueAsString(PayoutEnvelope.of("payout-list",
				new PayoutPage(false, items.size(), null, items))), true);
		}
		store.saveSubmission(new MockPayoutSubmission(key, payload, response.body(), response.status(), now), payouts);
		return response;
	}

	@Transactional(readOnly = true)
	public Reply replay(String key, String payload) {
		MockPayoutSubmission existing = store.submission(key);
		return existing == null ? error(400, "DUPLICATE_PAYOUT_REQUEST") : replay(existing, payload);
	}

	private Reply replay(MockPayoutSubmission existing, String payload) {
		if (!json.readTree(existing.getRequestPayload()).equals(json.readTree(payload))) {
			return error(409, "IDEMPOTENCY_KEY_CONFLICT");
		}
		return new Reply(existing.getHttpStatus(), existing.getResponsePayload(), false);
	}

	@Transactional(readOnly = true)
	public PayoutResponse get(String id) {
		MockPayout payout = store.find(id);
		return payout == null ? null : payout.response();
	}

	@Transactional(readOnly = true)
	public PayoutPage list(LocalDate from, LocalDate to, String cursor, int limit) {
		MockPayout previous = cursor == null ? null : store.find(cursor);
		if (cursor != null && previous == null) {
			return null;
		}
		List<MockPayout> matches = store.page(from, to, previous == null ? 0 : previous.getSequence(), limit + 1);
		boolean more = matches.size() > limit;
		List<PayoutResponse> items = matches.stream().limit(limit).map(MockPayout::response).toList();
		return new PayoutPage(more, items.size(), more ? items.getLast().id() : null, items);
	}

	public Reply error(int status, String code) {
		return new Reply(status, json.writeValueAsString(new PayoutError(code, code)), false);
	}

	private String validate(List<PayoutRequest> requests, LocalDate today) {
		if (requests == null || requests.isEmpty() || requests.size() > 100) {
			return "EXCEED_MAXIMUM_REQUESTS";
		}
		if (properties.getScenario() == Scenario.REJECT_BATCH) {
			return "INVALID_SELLER_INFO";
		}
		Set<String> ids = new HashSet<>();
		for (PayoutRequest request : requests) {
			if (request == null || request.refPayoutId() == null || request.refPayoutId().isBlank()
				|| request.refPayoutId().length() > 50 || request.transactionDescription() == null
				|| request.transactionDescription().length() > 7 || request.amount() == null
				|| !"KRW".equals(request.amount().currency()) || request.amount().value() == null
				|| request.amount().value().signum() <= 0 || request.amount().value().compareTo(LIMIT) >= 0
				|| request.amount().value().stripTrailingZeros().scale() > 2) {
				return "INVALID_PAYOUT_REQUEST";
			}
			if (request.destination() == null || request.destination().isBlank() || request.destination().equals("unregistered")) {
				return "INVALID_SELLER_INFO";
			}
			if (!ids.add(request.refPayoutId())) {
				return "DUPLICATE_PAYOUT_REQUEST";
			}
			if ("SCHEDULED".equals(request.scheduleType())) {
				LocalDate date = request.payoutDate();
				if (date == null || !date.isAfter(today) || date.isAfter(today.plusYears(1))
					|| date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
					return "INVALID_PAYOUT_DATE";
				}
			} else if (!"EXPRESS".equals(request.scheduleType()) || request.payoutDate() != null) {
				return "INVALID_PAYOUT_REQUEST";
			}
		}
		return null;
	}

	public record Reply(int status, String body, boolean firstAcceptance) {
	}
}
