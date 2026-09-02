package jabaclass.tosspayoutmock.presentation.controller.payout;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.nimbusds.jose.JOSEException;

import jabaclass.payout.contract.PayoutEncryption;
import jabaclass.payout.contract.PayoutEnvelope;
import jabaclass.payout.contract.PayoutPage;
import jabaclass.payout.contract.PayoutRequest;
import jabaclass.payout.contract.PayoutResponse;
import jabaclass.tosspayoutmock.application.service.payout.MockTossPayoutService;
import jabaclass.tosspayoutmock.application.service.payout.MockTossPayoutService.Reply;
import jabaclass.tosspayoutmock.infrastructure.config.MockTossPayoutProperties;
import jabaclass.tosspayoutmock.infrastructure.config.MockTossPayoutProperties.Scenario;
import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@RestController
@Profile("!payout-benchmark")
@RequestMapping("/v2/payouts")
@RequiredArgsConstructor
public class MockTossPayoutController {

	private static final TypeReference<List<PayoutRequest>> REQUESTS = new TypeReference<>() { };

	private final MockTossPayoutService payouts;
	private final MockTossPayoutProperties properties;
	private final ObjectMapper json;

	@PostMapping
	public ResponseEntity<String> request(
		@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
		@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
		@RequestHeader(value = PayoutEncryption.SECURITY_HEADER, required = false) String securityMode,
		@RequestBody String encrypted
	) throws InterruptedException, JOSEException {
		if (!authorized(authorization)) {
			return plain(payouts.error(401, "UNAUTHORIZED_KEY"));
		}
		if (!"ENCRYPTION".equals(securityMode)) {
			return plain(payouts.error(400, "INVALID_ENCRYPTION"));
		}

		PayoutEncryption encryption = new PayoutEncryption(properties.getSecurityKey());
		if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 300) {
			return encrypted(encryption, payouts.error(400, "INVALID_REQUEST"));
		}
		String payload;
		List<PayoutRequest> requests;
		try {
			payload = encryption.decrypt(encrypted);
			requests = json.readValue(payload, REQUESTS);
		} catch (java.text.ParseException | JOSEException e) {
			return encrypted(encryption, payouts.error(400, "INVALID_ENCRYPTION"));
		} catch (JacksonException e) {
			return encrypted(encryption, payouts.error(400, "INVALID_REQUEST"));
		}

		Reply reply;
		try {
			reply = payouts.submit(idempotencyKey, payload, requests);
		} catch (DataIntegrityViolationException e) {
			reply = payouts.replay(idempotencyKey, payload);
		}
		Scenario scenario = properties.getScenario();
		boolean slow = scenario == Scenario.SLOW_ALL_RESPONSES
			|| (scenario == Scenario.SLOW_FIRST_RESPONSE && reply.firstAcceptance());
		Thread.sleep(slow ? properties.getSlowResponseMs() : properties.getNetworkDelayMs());
		return encrypted(encryption, reply);
	}

	@GetMapping("/{id}")
	public ResponseEntity<?> get(
		@PathVariable String id, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization
	) throws InterruptedException {
		if (!authorized(authorization)) {
			return plain(payouts.error(401, "UNAUTHORIZED_KEY"));
		}
		Thread.sleep(properties.getNetworkDelayMs());
		PayoutResponse payout = payouts.get(id);
		return payout == null ? plain(payouts.error(404, "NOT_FOUND")) : ResponseEntity.ok(PayoutEnvelope.of("payout", payout));
	}

	@GetMapping
	public ResponseEntity<?> list(
		@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
		@RequestParam(required = false) LocalDate payoutDateGte, @RequestParam(required = false) LocalDate payoutDateLte,
		@RequestParam(required = false) String startingAfter, @RequestParam(defaultValue = "10") int limit
	) throws InterruptedException {
		if (!authorized(authorization)) {
			return plain(payouts.error(401, "UNAUTHORIZED_KEY"));
		}
		Thread.sleep(properties.getNetworkDelayMs());
		if (properties.getScenario() == Scenario.RATE_LIMIT_LIST) {
			return ResponseEntity.status(429).header(HttpHeaders.RETRY_AFTER, "2")
				.contentType(MediaType.APPLICATION_JSON).body(payouts.error(429, "TOO_MANY_REQUESTS").body());
		}
		LocalDate from = payoutDateGte == null ? LocalDate.of(1, 1, 1) : payoutDateGte;
		LocalDate to = payoutDateLte == null ? LocalDate.of(9999, 12, 31) : payoutDateLte;
		if (limit < 1 || limit > 10_000 || from.isAfter(to)) {
			return plain(payouts.error(400, "INVALID_REQUEST"));
		}
		PayoutPage page = payouts.list(from, to, startingAfter, limit);
		return page == null ? plain(payouts.error(400, "INVALID_REQUEST")) : ResponseEntity.ok(PayoutEnvelope.of("payout-list", page));
	}

	private boolean authorized(String authorization) {
		String expected = "Basic " + Base64.getEncoder()
			.encodeToString((properties.getApiKey() + ":").getBytes(StandardCharsets.UTF_8));
		return authorization != null && MessageDigest.isEqual(
			expected.getBytes(StandardCharsets.UTF_8), authorization.getBytes(StandardCharsets.UTF_8));
	}

	private static ResponseEntity<String> plain(Reply reply) {
		return ResponseEntity.status(reply.status()).contentType(MediaType.APPLICATION_JSON).body(reply.body());
	}

	private static ResponseEntity<String> encrypted(PayoutEncryption encryption, Reply reply) throws JOSEException {
		return ResponseEntity.status(reply.status()).contentType(MediaType.TEXT_PLAIN).body(encryption.encrypt(reply.body()));
	}
}
