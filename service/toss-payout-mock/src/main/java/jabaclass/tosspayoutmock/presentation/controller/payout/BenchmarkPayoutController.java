package jabaclass.tosspayoutmock.presentation.controller.payout;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.nimbusds.jose.JOSEException;

import jabaclass.payout.contract.PayoutEncryption;
import jabaclass.payout.contract.PayoutEnvelope;
import jabaclass.payout.contract.PayoutPage;
import jabaclass.payout.contract.PayoutRequest;
import jabaclass.payout.contract.PayoutResponse;
import jabaclass.tosspayoutmock.application.service.payout.BenchmarkPayoutResponses;
import jabaclass.tosspayoutmock.infrastructure.config.MockTossPayoutProperties;
import lombok.RequiredArgsConstructor;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@RestController
@Profile("payout-benchmark")
@RequiredArgsConstructor
public class BenchmarkPayoutController {

	public static final String NORMAL_PATH = "/v2/payouts";
	public static final String TIMEOUT_PATH = "/benchmark/timeout/v2/payouts";

	private static final TypeReference<List<PayoutRequest>> REQUESTS = new TypeReference<>() { };
	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	private final MockTossPayoutProperties properties;
	private final ObjectMapper json;
	private final BenchmarkPayoutResponses responses;

	@PostMapping(
		value = {NORMAL_PATH, "${mock-payout.benchmark-submit-path:/v2/payouts}"},
		consumes = MediaType.TEXT_PLAIN_VALUE,
		produces = MediaType.TEXT_PLAIN_VALUE
	)
	public String request(
		@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
		@RequestHeader("Idempotency-Key") String key,
		@RequestHeader(PayoutEncryption.SECURITY_HEADER) String securityMode,
		@RequestBody String body,
		HttpServletRequest request
	) throws java.text.ParseException, JOSEException, InterruptedException {
		String expected = "Basic " + Base64.getEncoder()
			.encodeToString((properties.getApiKey() + ":").getBytes(StandardCharsets.UTF_8));
		if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), authorization.getBytes(StandardCharsets.UTF_8))) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
		}
		if (!"ENCRYPTION".equals(securityMode)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}

		PayoutEncryption encryption = new PayoutEncryption(properties.getSecurityKey());
		String payload = encryption.decrypt(body);
		List<PayoutRequest> requests = json.readValue(payload, REQUESTS);
		if (requests == null || requests.isEmpty() || requests.size() > 100) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}

		boolean delayed = TIMEOUT_PATH.equals(request.getServletPath());
		String response = responses.respond(key, payload, delayed, () -> acceptedResponse(requests));
		return encryption.encrypt(response);
	}

	private String acceptedResponse(List<PayoutRequest> requests) {
		OffsetDateTime now = OffsetDateTime.now(SEOUL);
		List<PayoutResponse> items = requests.stream().map(request -> new PayoutResponse(
			"p-" + request.refPayoutId().replace("-", ""), request.refPayoutId(), request.destination(), request.scheduleType(),
			request.payoutDate() == null ? now.toLocalDate() : request.payoutDate(), request.amount(),
			"REQUESTED", now, null
		)).toList();
		return json.writeValueAsString(PayoutEnvelope.of("payout-list", new PayoutPage(false, items.size(), null, items)));
	}
}
