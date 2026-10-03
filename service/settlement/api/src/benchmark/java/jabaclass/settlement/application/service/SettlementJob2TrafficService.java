package jabaclass.settlement.application.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import jabaclass.settlement.application.dto.SettlementPaymentSource;
import jabaclass.settlement.application.dto.SettlementRefundSource;
import lombok.RequiredArgsConstructor;

@Profile("dev & benchmark-job2-shared-db")
@Service
@RequiredArgsConstructor
public class SettlementJob2TrafficService {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	static final String FIXTURE_SCOPE = "benchmark-job2-shared-db";

	private final SettlementTargetService settlementTargetService;

	public void register(UUID sellerId, UUID productId, long sequence, LocalDate occurredOn, boolean refund) {
		if (sequence < 0 || (refund && sequence == 0)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sequence는 0 이상이어야 합니다.");
		}
		LocalDateTime occurredAt = occurredOn.atStartOfDay(SEOUL).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
		if (refund) {
			registerRefund(sellerId, productId, sequence, occurredAt);
			return;
		}

		BigDecimal amount = BigDecimal.valueOf(10_000L + sequence % 1_000);
		settlementTargetService.registerPayment(new SettlementPaymentSource(
			fixtureId("event", sequence),
			fixtureId("order", sequence),
			fixtureId("payment", sequence),
			sellerId,
			productId,
			amount,
			occurredAt,
			FIXTURE_SCOPE + ":payment:" + sequence,
			amount,
			BigDecimal.ZERO,
			BigDecimal.ZERO,
			1
		));
	}

	private void registerRefund(UUID sellerId, UUID productId, long sequence, LocalDateTime occurredAt) {
		long original = sequence - 1;
		UUID refundId = fixtureId("refund", sequence);
		settlementTargetService.registerRefund(new SettlementRefundSource(
			fixtureId("refund-event", sequence), fixtureId("order", original), fixtureId("payment", original),
			refundId, sellerId, productId, BigDecimal.valueOf(5000), occurredAt.plusSeconds(1),
			refundId, FIXTURE_SCOPE + ":refund:" + sequence, 1
		));
	}

	private static UUID fixtureId(String type, long sequence) {
		return UUID.nameUUIDFromBytes((FIXTURE_SCOPE + ":" + type + ":" + sequence)
			.getBytes(StandardCharsets.UTF_8));
	}
}
