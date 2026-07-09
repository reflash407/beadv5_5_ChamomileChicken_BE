package jabaclass.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import jabaclass.payout.contract.PayoutAmount;
import jabaclass.payout.contract.PayoutWebhookSignature;
import jabaclass.settlement.application.exception.GlobalExceptionHandler;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.payout.PayoutBatch;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.PayoutRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementJpaRepository;
import jabaclass.settlement.presentation.controller.SettlementTransferAdminController;
import jabaclass.settlement.presentation.controller.TossPayoutWebhookController;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

@SpringBootTest(properties = "clients.payout.security-key=mock-webhook-signing-secret")
@ActiveProfiles("test")
class SettlementApplicationTests {

	@Autowired
	private SettlementTransferAdminController transfers;

	@Autowired
	private SettlementJpaRepository settlements;

	@Autowired
	private TossPayoutWebhookController webhook;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PayoutRepository payouts;

	@Autowired
	private TransactionTemplate transactions;

	@PersistenceContext
	private EntityManager entities;

	@Test
	void contextLoads() {
	}

	@Test
	void transferCheckExposesReviewStatusAndRejectsUnauthorizedRetry() throws Exception {
		Settlement settlement = newSettlement();
		UUID operationId = UUID.randomUUID();
		settlement.beginTransfer(operationId);
		settlement.requirePayoutReview();
		UUID id = settlements.saveAndFlush(settlement).getId();

		assertThat(transfers.check(id)).isEqualTo(SettlementStatus.NEEDS_REVIEW);
		assertThatThrownBy(() -> transfers.retry(id))
			.isInstanceOfSatisfying(BusinessException.class,
				error -> assertThat(error.getErrorCode()).isEqualTo(SettlementErrorCode.SETTLEMENT_TRANSFER_RETRY_NOT_ALLOWED));
		MockMvcBuilders.standaloneSetup(transfers)
			.setControllerAdvice(new GlobalExceptionHandler())
			.build()
			.perform(post("/api/v1/internal-batch/settlements/{id}/transfer-retry", id))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.message").value(SettlementErrorCode.SETTLEMENT_TRANSFER_RETRY_NOT_ALLOWED.getMessage()));
		assertThat(settlements.findById(id).orElseThrow().getTransferOperationId()).isEqualTo(operationId);
	}

	@Test
	void transferRetryRegistersOnlyAConfirmedTossFailureForNextBatchRun() {
		UUID reference = UUID.randomUUID();
		Settlement settlement = newSettlement();
		settlement.beginTransfer(reference);
		settlement.failTransfer();
		UUID id = settlements.saveAndFlush(settlement).getId();
		LocalDate date = LocalDate.now();
		transactions.executeWithoutResult(status -> {
			PayoutBatch batch = new PayoutBatch("2026-03", date, "test-scope", "[]");
			PayoutItem item = new PayoutItem(batch.getId(), id, reference, "seller", new BigDecimal("10000"),
				"KRW", date, null, 1);
			item.reject("INVALID_SELLER_INFO", Instant.now());
			batch.resolve(PayoutBatch.Status.REJECTED, "INVALID_SELLER_INFO", null);
			entities.persist(batch);
			entities.persist(item);
		});

		transfers.retry(id);
		transfers.retry(id);

		assertThat(settlements.findById(id).orElseThrow().getStatus()).isEqualTo(SettlementStatus.CREATED);
		assertThat(payouts.latest(id).getStatus()).isEqualTo(PayoutItem.Status.NOT_ACCEPTED);
		assertThat(payouts.latest(id).isRetryApproved()).isTrue();
	}

	@Test
	void signedWebhookIsStoredOnceAndInvalidSignatureCannotCreateInboxEntry() throws Exception {
		MockMvc mvc = MockMvcBuilders.standaloneSetup(webhook).setControllerAdvice(new GlobalExceptionHandler()).build();
		String eventId = UUID.randomUUID().toString();
		String route = "/api/v1/settlements/webhooks/toss-payout";
		String date = "2026-11-15T09:00:00+09:00";
		byte[] payload = """
			{"eventType":"payout.changed","eventId":"%s","entityBody":{"id":"provider-id","status":"COMPLETED"}}
			""".formatted(eventId).getBytes(java.nio.charset.StandardCharsets.UTF_8);
		mvc.perform(post(route).contentType(MediaType.APPLICATION_JSON).content(payload)
				.header(PayoutWebhookSignature.TRANSMISSION_TIME, date).header(PayoutWebhookSignature.SIGNATURE, "v1:bad"))
			.andExpect(status().isUnauthorized());
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payout_webhook_inbox WHERE event_id = ?", Integer.class, eventId))
			.isZero();

		String signature = PayoutWebhookSignature.sign(payload, date, "mock-webhook-signing-secret");
		for (int transmission = 0; transmission < 2; transmission++) {
			mvc.perform(post(route).contentType(MediaType.APPLICATION_JSON).content(payload)
					.header(PayoutWebhookSignature.TRANSMISSION_TIME, date)
					.header(PayoutWebhookSignature.SIGNATURE, "v1:bad," + signature))
				.andExpect(status().isOk());
		}
		assertThat(jdbc.queryForObject("""
			SELECT COUNT(*) FROM payout_webhook_inbox WHERE event_id = ? AND processed_at IS NULL
			""", Integer.class, eventId)).isEqualTo(1);
	}

	private Settlement newSettlement() {
		BigDecimal amount = new BigDecimal("10000");

		return Settlement.createCalculated(
			UUID.randomUUID(),
			"2026-03",
			amount,
			BigDecimal.ZERO,
			BigDecimal.ZERO,
			amount
		);
	}
}
