package jabaclass.settlement.infrastructure.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.payout.contract.PayoutAmount;
import jabaclass.settlement.application.port.external.PayoutPort.Page;
import jabaclass.payout.contract.PayoutResponse;
import jabaclass.payout.contract.PayoutWebhook;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.PayoutErrorCode;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.application.exception.PayoutLookupException;
import jabaclass.settlement.application.port.external.PayoutPort.Submission;
import jabaclass.settlement.domain.model.payout.PayoutItem.Status;
import jabaclass.settlement.domain.model.payout.PayoutObservation;
import jabaclass.settlement.application.service.payout.PayoutLifecycle;
import jabaclass.settlement.application.service.payout.PayoutLifecycle.Claim;
import jabaclass.settlement.application.service.payout.PayoutObservationService;
import jabaclass.settlement.application.service.payout.PayoutObservationService.Result;
import jabaclass.settlement.application.service.payout.PayoutPolicy;
import jabaclass.settlement.application.service.payout.PayoutPreparationService;
import jabaclass.settlement.application.service.payout.PayoutSubmissionCircuit;
import jabaclass.settlement.application.service.payout.PayoutSubmissionCircuit.Permit;
import jabaclass.settlement.application.service.payout.PayoutWebhookWorker;
import jabaclass.settlement.application.service.payout.SettlementOffsetService;
import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.PayoutRepository;
import jabaclass.settlement.domain.repository.PayoutSubmissionPauseRepository;
import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher;
import jabaclass.settlement.infrastructure.batch.support.TossPayoutMockProcess;
import jabaclass.settlement.infrastructure.client.payout.TossPayoutClient;
import jabaclass.settlement.infrastructure.persistence.PayoutPreparationJdbcRepository;
import jabaclass.settlement.infrastructure.persistence.PayoutSubmissionJdbcRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementOffsetJdbcRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementJpaRepository;

@SpringBootTest(properties = {
	"spring.datasource.url=jdbc:h2:mem:toss-payout-job;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
	"clients.transfer.read-timeout-ms=900",
	"clients.payout.api-key=mock_payout_key",
	"clients.payout.security-key=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
	"settlement.batch.payout.immediate-backoff-ms=10",
	"settlement.batch.payout.parallelism=2",
	"settlement.batch.payout.retry-delay-ms=10"
})
@ActiveProfiles("test")
@DirtiesContext
class TossPayoutJobTest {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final String MONTH = YearMonth.now(SEOUL).minusMonths(2).toString();
	private static final TossPayoutMockProcess MOCK = new TossPayoutMockProcess(
		"--mock-payout.scenario=SLOW_FIRST_RESPONSE", "--mock-payout.slow-response-ms=1900",
		"--mock-payout.network-delay-ms=5", "--mock-payout.processing-delay-ms=60000"
	);

	@DynamicPropertySource
	static void providerProperties(DynamicPropertyRegistry registry) {
		registry.add("clients.payout.base-url", MOCK::url);
	}

	@AfterAll
	static void stopMock() {
		MOCK.close();
	}

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private SettlementJpaRepository settlements;

	@Autowired
	private SettlementBatchJobLauncher jobs;

	@MockitoSpyBean
	private PayoutPreparationService preparation;

	@MockitoSpyBean
	private PayoutPreparationJdbcRepository preparationJdbc;

	@Autowired
	private SettlementOffsetService offsets;

	@MockitoSpyBean
	private SettlementOffsetJdbcRepository offsetJdbc;

	@Autowired
	private PayoutLifecycle lifecycle;

	@Autowired
	private PayoutRepository payoutStore;

	@Autowired
	private PayoutSubmissionPauseRepository pauses;

	@Autowired
	private PayoutPolicy policy;

	@Autowired
	private PayoutObservationService observations;

	@Autowired
	private PayoutWebhookWorker webhooks;

	@MockitoSpyBean
	private TossPayoutClient provider;

	@MockitoSpyBean
	private PayoutSubmissionJdbcRepository submissions;

	@Autowired
	private ObjectMapper json;

	@BeforeEach
	void clean() {
		jdbc.update("DELETE FROM payout_submission_pauses");
		jdbc.update("DELETE FROM settlement_offset_results");
		jdbc.update("DELETE FROM settlement_offsets");
		jdbc.update("DELETE FROM payout_status_history");
		jdbc.update("DELETE FROM payout_items");
		jdbc.update("DELETE FROM payout_batches");
		jdbc.update("DELETE FROM payout_webhook_inbox");
		jdbc.update("DELETE FROM payout_reconciliation_findings");
		jdbc.update("DELETE FROM settlement_payout_destinations");
		settlements.deleteAllInBatch();
	}

	@Test
	void openCircuitSurvivesANewExecutionAndAllowsOnlyOneProbeWhenDue() {
		UUID preparedSettlement = eligible("destination-" + UUID.randomUUID());
		UUID batch = preparation.prepare(MONTH, LocalDate.now(SEOUL), provider.scope(), List.of(preparedSettlement));
		UUID unpreparedSettlement = eligible("destination-" + UUID.randomUUID());
		Instant now = Instant.now();
		PayoutSubmissionCircuit firstProcess = new PayoutSubmissionCircuit(pauses, policy, 2, 2, 50, 50, 2000, 60000);
		Submission failed = Submission.transportFailure("HTTP_503", Duration.ZERO, false);
		for (int call = 0; call < 2; call++) {
			Permit permit = firstProcess.acquire(provider.scope(), now);
			assertThat(permit).isNotNull();
			firstProcess.record(permit, failed, 1L, now);
		}
		assertThat(pauses.find(provider.scope()).resumeAt()).isAfter(now);
		doReturn(new Submission(Submission.Outcome.ACCEPTED, List.of(
			receiptFor(preparedSettlement, UUID.randomUUID().toString().replace("-", ""), LocalDate.now(SEOUL))),
			null, Duration.ZERO, false)).when(provider).submit(anyString(), anyString());

		JobExecution deferred = jobs.startRequestedJob("transfer-parallel", MONTH, UUID.randomUUID());
		assertThat(deferred.getExitStatus().getExitCode()).isEqualTo("PAYOUT_DEFERRED");
		assertThat(deferred.getExecutionContext().getString("payoutResumeAt")).isNotBlank();
		assertThat(count("payout_batches", "status = 'PREPARED' AND attempt_count = 0 "
			+ "AND first_send_started_at IS NULL AND lease_token IS NULL")).isEqualTo(1);
		assertThat(count("payout_batches", "1=1")).isEqualTo(1);
		verify(provider, never()).submit(anyString(), anyString());

		jdbc.update("UPDATE payout_submission_pauses SET resume_at = ? WHERE provider_scope = ?",
			OffsetDateTime.now().minusSeconds(1), provider.scope());
		assertThat(jobs.startRequestedJob("transfer-parallel", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);

		String originalPayload = jdbc.queryForObject("SELECT request_payload FROM payout_batches WHERE id = ?",
			String.class, batch);
		verify(provider).submit(originalPayload, batch.toString());
		assertThat(count("payout_batches", "status = 'ACCEPTED' AND attempt_count = 1")).isEqualTo(1);
		assertThat(settlements.findById(unpreparedSettlement).orElseThrow().getStatus())
			.isEqualTo(SettlementStatus.CREATED);
		assertThat(pauses.find(provider.scope())).isNull();
	}

	@Test
	void openCircuitDefersRecoveryPostWithoutChangingAnUncertainSubmission() {
		UUID settlement = eligible("destination-" + UUID.randomUUID());
		UUID batch = preparation.prepare(MONTH, LocalDate.now(SEOUL), provider.scope(), List.of(settlement));
		Instant originalSend = Instant.now().minusSeconds(2);
		Claim claim = lifecycle.claimSend(batch, provider.scope(), originalSend, false);
		lifecycle.completeSubmission(claim, Submission.uncertain("RESPONSE_TIMEOUT", Duration.ZERO, true), originalSend);
		pauses.postpone(provider.scope(), Instant.now().plusSeconds(60));

		assertThat(jobs.startRequestedJob("transfer-reconcile", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		verify(provider, never()).submit(anyString(), anyString());
		assertThat(count("payout_batches", "status = 'UNKNOWN' AND attempt_count = 1 AND lease_token IS NULL")).isEqualTo(1);
		assertThat(settlements.findById(settlement).orElseThrow().getStatus()).isEqualTo(SettlementStatus.PENDING);
	}

	@Test
	void groupsOneHundredAndReplaysTheFrozenRequestAfterTheProviderCommits() {
		for (int index = 0; index < 101; index++) {
			eligible("destination-" + UUID.randomUUID());
		}
		doAnswer(invocation -> {
			assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
			String key = invocation.getArgument(1);
			assertThat(jdbc.queryForObject(
				"SELECT request_payload FROM payout_batches WHERE idempotency_key = ? AND status = 'SENDING'",
				String.class, key)).isEqualTo(invocation.getArgument(0));
			assertThat(jdbc.queryForObject(
				"SELECT COUNT(*) FROM payout_items i JOIN payout_batches b ON i.batch_id = b.id WHERE b.idempotency_key = ?",
				Integer.class, key)).isBetween(1, 100);
			return invocation.callRealMethod();
		}).when(provider).submit(anyString(), anyString());

		assertThat(jobs.startRequestedJob("transfer", MONTH, UUID.randomUUID()).getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(jdbc.queryForList("SELECT COUNT(*) FROM payout_items GROUP BY batch_id", Integer.class))
			.containsExactlyInAnyOrder(100, 1);
		assertThat(jdbc.queryForList("SELECT attempt_count FROM payout_batches", Integer.class)).containsOnly(2);
		assertThat(count("payout_items", "status = 'ACCEPTED' AND toss_payout_id IS NOT NULL")).isEqualTo(101);
		assertThat(count("settlements", "status = 'COMPLETED'")).isZero();
		assertThat(jobs.startRequestedJob("transfer", MONTH, UUID.randomUUID()).getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(count("payout_items", "attempt_no = 1")).isEqualTo(101);
	}

	@Test
	void processesTwoRequestsAtTheSameTimeAndWritesBothResponses() {
		UUID first = eligible("destination-" + UUID.randomUUID());
		preparation.prepare(MONTH, LocalDate.now(SEOUL), provider.scope(), List.of(first));
		UUID second = eligible("destination-" + UUID.randomUUID());
		preparation.prepare(MONTH, LocalDate.now(SEOUL), provider.scope(), List.of(second));
		CountDownLatch enteringProvider = new CountDownLatch(2);
		doAnswer(invocation -> {
			assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
			enteringProvider.countDown();
			assertThat(enteringProvider.await(5, TimeUnit.SECONDS)).isTrue();
			return invocation.callRealMethod();
		}).when(provider).submit(anyString(), anyString());

		assertThat(jobs.startRequestedJob("transfer-parallel", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		assertThat(count("payout_batches", "status = 'ACCEPTED'")).isEqualTo(2);
		assertThat(count("payout_items", "status = 'ACCEPTED' AND toss_payout_id IS NOT NULL")).isEqualTo(2);
	}

	@Test
	void retriesReceiptInAFreshTransactionWithoutResendingThePayout() {
		UUID settlementId = eligible("destination-db-retry");
		LocalDate date = LocalDate.now(SEOUL);
		preparation.prepare(MONTH, date, provider.scope(), List.of(settlementId));
		PayoutObservation receipt = receiptFor(settlementId, "db-retry-receipt", date);
		doReturn(new Submission(Submission.Outcome.ACCEPTED, List.of(receipt), null, Duration.ZERO, false))
			.when(provider).submit(anyString(), anyString());

		AtomicInteger writeAttempts = new AtomicInteger();
		doAnswer(invocation -> {
			int attempt = writeAttempts.incrementAndGet();
			if (attempt == 2) {
				assertThat(count("payout_items", "toss_payout_id IS NOT NULL")).isZero();
			}
			invocation.callRealMethod();
			if (attempt == 1) {
				throw new CannotAcquireLockException("transient write lock failure");
			}
			return null;
		}).when(submissions).saveReceipts(anyList());

		assertThat(jobs.startRequestedJob("transfer", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		assertThat(writeAttempts.get()).isEqualTo(2);
		assertThat(count("payout_items", "status = 'ACCEPTED'")).isEqualTo(1);
		assertThat(count("payout_batches", "status = 'ACCEPTED' AND attempt_count = 1")).isEqualTo(1);
		verify(provider).submit(anyString(), anyString());
	}

	@Test
	void rollsBackTheReceiptsAndRequiresReviewWhenAProviderIdAlreadyBelongsToAnotherBatch() {
		Instant now = Instant.now();
		LocalDate today = LocalDate.now(SEOUL);
		String existingProviderId = "already-assigned";
		UUID owner = eligible("destination-owner");
		UUID ownerBatch = preparation.prepare(MONTH, today, provider.scope(), List.of(owner));
		Claim ownerClaim = lifecycle.claimSend(ownerBatch, provider.scope(), now, false);
		lifecycle.completeSubmission(ownerClaim, new Submission(Submission.Outcome.ACCEPTED,
			List.of(receiptFor(owner, existingProviderId, today)), null, Duration.ZERO, false), now);

		UUID other = eligible("destination-other");
		UUID conflicting = eligible("destination-conflicting");
		UUID nextBatch = preparation.prepare(MONTH, today, provider.scope(), List.of(other, conflicting));
		Claim nextClaim = lifecycle.claimSend(nextBatch, provider.scope(), now, false);
		lifecycle.completeSubmission(nextClaim, new Submission(Submission.Outcome.ACCEPTED,
			List.of(receiptFor(other, "fresh-provider-id", today), receiptFor(conflicting, existingProviderId, today)),
			null, Duration.ZERO, false), now);

		assertThat(jdbc.queryForObject("SELECT settlement_id FROM payout_items WHERE toss_payout_id = ?",
			UUID.class, existingProviderId)).isEqualTo(owner);
		assertThat(jdbc.queryForList("SELECT status FROM payout_items WHERE batch_id = ? AND toss_payout_id IS NULL",
			String.class, nextBatch)).containsExactly("AWAITING_ACCEPTANCE", "AWAITING_ACCEPTANCE");
		assertThat(jdbc.queryForObject("SELECT status FROM payout_batches WHERE id = ?",
			String.class, nextBatch)).isEqualTo("NEEDS_REVIEW");
		assertThat(count("payout_reconciliation_findings", "kind = 'PAYOUT_EVIDENCE_MISMATCH'")).isEqualTo(1);
		assertThat(settlements.findAllById(List.of(other, conflicting)))
			.extracting(Settlement::getStatus).containsExactly(SettlementStatus.NEEDS_REVIEW, SettlementStatus.NEEDS_REVIEW);
	}

	@Test
	void reusesTheDeferredBatchAndReadsUnpreparedSettlementsOnTheNextRun() {
		UUID first = eligible("destination-" + UUID.randomUUID());
		UUID batch = preparation.prepare(MONTH, LocalDate.now(SEOUL), provider.scope(), List.of(first));
		String payload = jdbc.queryForObject("SELECT request_payload FROM payout_batches WHERE id = ?", String.class, batch);
		UUID next = eligible("destination-" + UUID.randomUUID());
		doReturn(Submission.rateLimited(Duration.ofMinutes(5))).doAnswer(invocation -> {
			UUID requestId = UUID.fromString(invocation.getArgument(1));
			List<PayoutObservation> receipts = payoutStore.items(requestId).stream().map(item ->
				new PayoutObservation(item.getId().toString().replace("-", ""), item.getRefPayoutId(),
					item.getDestination(), item.getExpectedPayoutDate(), item.getCurrency(), item.getAmount(),
					Status.ACCEPTED, "REQUESTED", null)).toList();
			return new Submission(Submission.Outcome.ACCEPTED, receipts, null, Duration.ZERO, false);
		}).when(provider).submit(anyString(), anyString());

		assertThat(jobs.startRequestedJob("transfer", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);

		verify(provider).submit(anyString(), anyString());
		assertThat(count("payout_batches", "status = 'PREPARED' AND last_error_code = 'HTTP_429'")).isEqualTo(1);
		assertThat(payoutStore.items(batch)).allMatch(item -> item.getStatus() == Status.AWAITING_ACCEPTANCE);
		assertThat(count("payout_batches", "1=1")).isEqualTo(1);
		assertThat(settlements.findById(next).orElseThrow().getStatus()).isEqualTo(SettlementStatus.CREATED);

		assertThat(lifecycle.claimSend(batch, provider.scope(), Instant.now(), false)).isNull();
		jdbc.update("UPDATE payout_batches SET next_retry_at = ? WHERE id = ?",
			OffsetDateTime.now().minusMinutes(1), batch);

		assertThat(jobs.startRequestedJob("transfer", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		verify(provider, times(2)).submit(payload, batch.toString());
		assertThat(count("payout_items", "attempt_no = 1 AND status = 'ACCEPTED'")).isEqualTo(2);
	}

	@Test
	void reusesThePreparedRequestAfterARateLimitOnThePreviousDay() {
		UUID settlement = eligible("destination-" + UUID.randomUUID());
		Instant yesterday = Instant.now().minus(Duration.ofDays(1));
		UUID batch = preparation.prepare(MONTH, yesterday.atZone(SEOUL).toLocalDate(), provider.scope(), List.of(settlement));
		Claim first = lifecycle.claimSend(batch, provider.scope(), yesterday, false);
		lifecycle.completeSubmission(first, Submission.rateLimited(Duration.ofMinutes(5)), yesterday);

		PayoutObservation accepted = receiptFor(settlement, "payout-after-midnight", LocalDate.now(SEOUL));
		doReturn(new Submission(Submission.Outcome.ACCEPTED, List.of(accepted), null, Duration.ZERO, false))
			.when(provider).submit(anyString(), anyString());

		assertThat(jobs.startRequestedJob("transfer", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		verify(provider).submit(first.payload(), first.idempotencyKey());
		assertThat(count("payout_batches", "status = 'ACCEPTED' AND attempt_count = 2")).isEqualTo(1);
		assertThat(count("payout_items", "status = 'ACCEPTED' AND attempt_no = 1")).isEqualTo(1);
	}

	@Test
	void rateLimitAfterUncertainResponseKeepsTheOriginalSubmissionUncertain() {
		UUID settlement = eligible("destination-" + UUID.randomUUID());
		UUID batch = preparation.prepare(MONTH, LocalDate.now(SEOUL), provider.scope(), List.of(settlement));
		Instant now = Instant.now();
		Claim first = lifecycle.claimSend(batch, provider.scope(), now, false);
		lifecycle.completeSubmission(first, Submission.uncertain("RESPONSE_TIMEOUT", Duration.ZERO, true), now);
		Claim retry = lifecycle.claimSend(batch, provider.scope(), now, true);

		lifecycle.completeSubmission(retry, Submission.rateLimited(Duration.ofMinutes(5)), now);

		assertThat(count("payout_batches", "status = 'UNKNOWN' AND last_error_code = 'HTTP_429'")).isEqualTo(1);
	}

	@Test
	void preparationRechecksReviewStatusBeforeConsumingAnApprovedRetry() {
		UUID settlementId = eligible("destination-review-retry");
		LocalDate date = LocalDate.now(SEOUL);
		Instant now = Instant.now();
		UUID firstBatch = preparation.prepare(MONTH, date, provider.scope(), List.of(settlementId));
		Claim claim = lifecycle.claimSend(firstBatch, provider.scope(), now, false);
		lifecycle.completeSubmission(claim,
			new Submission(Submission.Outcome.REJECTED, List.of(), "INVALID_SELLER_INFO", Duration.ZERO, false), now);
		PayoutObservation earlier = receiptFor(settlementId, "prior-payout-id", date);

		jdbc.update("UPDATE settlements SET status = 'CREATED', transfer_operation_id = NULL WHERE id = ?", settlementId);
		jdbc.update("UPDATE payout_items SET retry_approved = TRUE WHERE settlement_id = ?", settlementId);
		jdbc.update("UPDATE payout_batches SET status = 'NEEDS_REVIEW' WHERE id = ?", firstBatch);

		assertThat(preparation.prepare(MONTH, date, provider.scope(), List.of(settlementId))).isNull();
		assertThat(count("payout_items", "retry_approved = TRUE")).isEqualTo(1);

		jdbc.update("UPDATE payout_batches SET status = 'REJECTED' WHERE id = ?", firstBatch);

		UUID retryBatch = preparation.prepare(MONTH, date, provider.scope(), List.of(settlementId));
		assertThat(retryBatch).isNotNull();
		assertThat(count("payout_items", "attempt_no = 2")).isEqualTo(1);
		assertThat(count("payout_items", "retry_approved = TRUE")).isZero();
		assertThat(jdbc.queryForList("""
			SELECT h.source || ':' || h.next_status
			FROM payout_status_history h JOIN payout_items i ON i.id = h.payout_item_id
			WHERE i.settlement_id = ?
			ORDER BY h.id
			""", String.class, settlementId)).containsExactly(
				"PREPARED:AWAITING_ACCEPTANCE", "POST_RESPONSE:NOT_ACCEPTED", "RETRY_PREPARED:AWAITING_ACCEPTANCE");

		PayoutObservation conflictingSuccess = new PayoutObservation(earlier.id(), earlier.refPayoutId(),
			earlier.destination(), date, earlier.currency(), earlier.amount(), Status.SUCCEEDED, "COMPLETED", null);
		assertThat(observations.observe(provider.scope(), conflictingSuccess, now)).isEqualTo(Result.MANUAL_REVIEW);
		assertThat(lifecycle.claimSend(retryBatch, provider.scope(), now, false)).isNull();
		assertThat(jdbc.queryForObject("SELECT status FROM payout_batches WHERE id = ?", String.class, retryBatch))
			.isEqualTo("NEEDS_REVIEW");
		assertThat(jdbc.queryForObject("SELECT attempt_count FROM payout_batches WHERE id = ?", Integer.class, retryBatch))
			.isZero();
	}

	@Test
	void incompleteReceiptIsRecoverableAndConfirmedConflictStopsAutomaticProcessing() throws Exception {
		UUID settlementId = eligible("destination-manual-review");
		Instant now = Instant.now();
		LocalDate date = now.atZone(SEOUL).toLocalDate();
		UUID batchId = preparation.prepare(MONTH, date, provider.scope(), List.of(settlementId));
		Claim claim = lifecycle.claimSend(batchId, provider.scope(), now, false);
		lifecycle.completeSubmission(claim,
			new Submission(Submission.Outcome.ACCEPTED, List.of(), null, Duration.ZERO, false), now);

		assertThat(count("payout_batches", "status = 'UNKNOWN' AND next_retry_at IS NOT NULL")).isEqualTo(1);
		Claim replay = lifecycle.claimSend(batchId, provider.scope(), now, true);
		assertThat(replay.idempotencyKey()).isEqualTo(claim.idempotencyKey());
		lifecycle.completeSubmission(replay,
			new Submission(Submission.Outcome.REJECTED, List.of(), "INVALID_SELLER_INFO", Duration.ZERO, false), now);
		assertThat(count("payout_batches", "status = 'UNKNOWN' AND next_retry_at IS NOT NULL")).isEqualTo(1);

		PayoutObservation expected = receiptFor(settlementId, "manual-review-id", date);
		PayoutObservation incomplete = new PayoutObservation(expected.id(), expected.refPayoutId(),
			null, date, expected.currency(), expected.amount(), Status.ACCEPTED, "REQUESTED", null);
		assertThat(observations.observe(provider.scope(), incomplete, now)).isEqualTo(Result.UNMATCHED);
		assertThat(count("payout_batches", "status = 'UNKNOWN'")).isEqualTo(1);

		PayoutObservation differentAmount = new PayoutObservation(expected.id(), expected.refPayoutId(),
			expected.destination(), date, expected.currency(), BigDecimal.ONE, Status.SUCCEEDED, "COMPLETED", null);
		assertThat(observations.observe(provider.scope(), differentAmount, now)).isEqualTo(Result.MANUAL_REVIEW);

		PayoutResponse result = new PayoutResponse(expected.id(), expected.refPayoutId(), expected.destination(),
			"EXPRESS", date, new PayoutAmount(expected.currency(), expected.amount()), "COMPLETED", null, null);
		PayoutWebhook event = new PayoutWebhook("payout.changed", UUID.randomUUID().toString(),
			OffsetDateTime.now(), "2022-11-16", "payout", result);
		jdbc.update("""
			INSERT INTO payout_webhook_inbox (event_id, payload, received_at, next_retry_at, attempt_count)
			VALUES (?, ?, ?, ?, 0)
			""", event.eventId(), json.writeValueAsString(event), now, now);

		assertThat(jobs.startRequestedJob("transfer-reconcile", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		assertThat(count("payout_batches", "status = 'NEEDS_REVIEW' AND next_retry_at IS NULL")).isEqualTo(1);
		assertThat(count("payout_webhook_inbox", "last_error_code = 'PAYOUT_MANUAL_REVIEW'")).isEqualTo(1);
		assertThat(settlements.findById(settlementId).orElseThrow().getStatus()).isEqualTo(SettlementStatus.NEEDS_REVIEW);
		verify(provider, never()).list(any(LocalDate.class), any(LocalDate.class), isNull(), eq(1000));
		verify(provider, never()).get(anyString());
		verify(provider, never()).submit(anyString(), anyString());
	}

	@Test
	void dueItemLimitAppliesToTheCurrentProviderScopeOnly() {
		Instant now = Instant.now();
		LocalDate date = now.atZone(SEOUL).toLocalDate();
		UUID oldSettlement = eligible("destination-old-scope");
		UUID currentSettlement = eligible("destination-current-scope");
		String oldScope = "previous-toss-api-key";
		UUID oldBatch = preparation.prepare(MONTH, date, oldScope, List.of(oldSettlement));
		UUID currentBatch = preparation.prepare(MONTH, date, provider.scope(), List.of(currentSettlement));
		Claim oldClaim = lifecycle.claimSend(oldBatch, oldScope, now, false);
		Claim currentClaim = lifecycle.claimSend(currentBatch, provider.scope(), now, false);
		lifecycle.completeSubmission(oldClaim, new Submission(Submission.Outcome.ACCEPTED,
			List.of(receiptFor(oldSettlement, "old-scope-id", date)), null, Duration.ZERO, false), now);
		lifecycle.completeSubmission(currentClaim, new Submission(Submission.Outcome.ACCEPTED,
			List.of(receiptFor(currentSettlement, "current-scope-id", date)), null, Duration.ZERO, false), now);
		jdbc.update("UPDATE payout_items SET next_check_at = ? WHERE batch_id = ?", now.minusSeconds(20), oldBatch);
		jdbc.update("UPDATE payout_items SET next_check_at = ? WHERE batch_id = ?", now.minusSeconds(10), currentBatch);

		UUID currentItem = jdbc.queryForObject("SELECT id FROM payout_items WHERE batch_id = ?", UUID.class, currentBatch);
		assertThat(payoutStore.dueItemIds(provider.scope(), now, 1)).containsExactly(currentItem);
	}

	@Test
	void filtersIneligibleSettlementsBeforePreparingThePayoutBatch() {
		YearMonth month = YearMonth.parse(MONTH);
		for (int index = 1; index <= 100; index++) {
			UUID seller = new UUID(0, index);
			saveSettlement(seller, month, "10000");
			if (index % 2 == 0) {
				jdbc.update("INSERT INTO settlement_payout_destinations (seller_id, destination, enabled) VALUES (?, ?, FALSE)",
					seller, "destination-" + seller);
			}
		}
		UUID eligibleSeller = new UUID(0, 101);
		UUID eligibleSettlement = saveSettlement(eligibleSeller, month, "10000");
		jdbc.update("INSERT INTO settlement_payout_destinations (seller_id, destination, enabled) VALUES (?, ?, TRUE)",
			eligibleSeller, "destination-" + eligibleSeller);
		UUID offsetSeller = new UUID(0, 102);
		saveSettlement(offsetSeller, month.minusMonths(1), "-20000");
		saveSettlement(offsetSeller, month, "10000");
		jdbc.update("INSERT INTO settlement_payout_destinations (seller_id, destination, enabled) VALUES (?, ?, TRUE)",
			offsetSeller, "destination-" + offsetSeller);

		assertThat(jobs.startRequestedJob("transfer", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);

		verify(preparation).prepare(eq(MONTH), any(LocalDate.class), anyString(), anyList());
		verify(preparation).prepare(eq(MONTH), any(LocalDate.class), anyString(), eq(List.of(eligibleSettlement)));
		assertThat(jdbc.queryForList("SELECT settlement_id FROM payout_items WHERE status = 'ACCEPTED'", UUID.class))
			.containsExactly(eligibleSettlement);
		assertThat(count("settlement_offsets", "1 = 1")).isEqualTo(1);
		assertThat(jdbc.queryForList("SELECT payout_amount FROM settlement_offset_results", BigDecimal.class))
			.containsExactly(BigDecimal.ZERO.setScale(2));
		assertThat(count("settlements", "status = 'CREATED'")).isEqualTo(102);
	}

	@Test
	void rejectsTheWholeSubmissionWhenOneDestinationIsInvalid() {
		eligible("unregistered");
		eligible("destination-" + UUID.randomUUID());
		assertThat(jobs.startRequestedJob("transfer", MONTH, UUID.randomUUID()).getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(count("payout_batches", "status = 'REJECTED' AND last_error_code = 'INVALID_SELLER_INFO'")).isEqualTo(1);
		assertThat(count("payout_items", "status = 'NOT_ACCEPTED' AND toss_payout_id IS NULL")).isEqualTo(2);
		assertThat(jobs.startRequestedJob("transfer", MONTH, UUID.randomUUID()).getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(count("payout_items", "attempt_no = 1")).isEqualTo(2);
	}

	@Test
	void recoveryFindsAnAcceptedPostSentTheDayAfterPreparation() {
		UUID id = eligible("destination-" + UUID.randomUUID());
		Instant now = Instant.now();
		LocalDate preparedDate = now.atZone(SEOUL).toLocalDate().minusDays(1);
		UUID batch = preparation.prepare(MONTH, preparedDate, provider.scope(), List.of(id));
		Claim original = lifecycle.claimSend(batch, provider.scope(), now, false);
		assertThat(provider.submit(original.payload(), original.idempotencyKey()).immediateRetry()).isTrue();
		jdbc.update("UPDATE payout_batches SET lease_until = ? WHERE id = ?", now.minusSeconds(1), batch);

		assertThat(jobs.startRequestedJob("transfer-reconcile", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		assertThat(count("payout_batches", "status = 'ACCEPTED' AND attempt_count = 1")).isEqualTo(1);
		assertThat(count("payout_items", "status = 'ACCEPTED' AND toss_payout_id IS NOT NULL")).isEqualTo(1);

		String ref = jdbc.queryForObject("SELECT ref_payout_id FROM payout_items", String.class);
		String providerId = jdbc.queryForObject("SELECT toss_payout_id FROM payout_items", String.class);
		String destination = jdbc.queryForObject("SELECT destination FROM payout_items", String.class);
		PayoutObservation done = new PayoutObservation(providerId, ref, destination, LocalDate.now(SEOUL),
			"KRW", new BigDecimal("10000"), Status.SUCCEEDED, "COMPLETED", null);
		assertThat(observations.observe(provider.scope(), done, Instant.now())).isEqualTo(Result.APPLIED);
		assertThat(observations.observe(provider.scope(), provider.get(providerId), Instant.now())).isEqualTo(Result.APPLIED);
		assertThat(count("payout_items", "status = 'SUCCEEDED'")).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT status FROM settlements WHERE id = ?", String.class, id))
			.isEqualTo("COMPLETED");
	}

	@Test
	void aMissingExpiredSubmissionIsSentForReviewWithoutIssuingAnotherPost() {
		UUID id = eligible("destination-" + UUID.randomUUID());
		Instant old = Instant.now().minusSeconds(16 * 86400L);
		UUID batch = preparation.prepare(MONTH, old.atZone(SEOUL).toLocalDate(), provider.scope(), List.of(id));
		lifecycle.claimSend(batch, provider.scope(), old, false);

		assertThat(jobs.startRequestedJob("transfer-reconcile", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		assertThat(count("payout_batches", "status = 'NEEDS_REVIEW' AND attempt_count = 1")).isEqualTo(1);
		assertThat(count("payout_items", "status = 'AWAITING_ACCEPTANCE'")).isEqualTo(1);
		assertThat(settlements.findById(id).orElseThrow().getStatus()).isEqualTo(SettlementStatus.NEEDS_REVIEW);
	}

	@Test
	void anUncertainSubmissionKeepsTheSettlementPendingDuringAutomaticRecovery() {
		UUID id = eligible("destination-" + UUID.randomUUID());
		Instant now = Instant.now();
		UUID batch = preparation.prepare(MONTH, LocalDate.now(SEOUL), provider.scope(), List.of(id));
		Claim claim = lifecycle.claimSend(batch, provider.scope(), now, false);

		lifecycle.completeSubmission(claim, Submission.uncertain("RESPONSE_TIMEOUT", Duration.ZERO, true), now);

		assertThat(count("payout_batches", "status = 'UNKNOWN'")).isEqualTo(1);
		assertThat(settlements.findById(id).orElseThrow().getStatus()).isEqualTo(SettlementStatus.PENDING);
	}

	@Test
	void recordsOffsetsEvenWithoutASendAndPaysOnlyTheRemainderOnce() {
		UUID seller = UUID.randomUUID();
		String destination = "destination-" + seller;
		YearMonth month = YearMonth.parse(MONTH);
		UUID negative = saveSettlement(seller, month.minusMonths(2), "-50000");
		UUID partial = saveSettlement(seller, month.minusMonths(1), "20000");
		UUID current = saveSettlement(seller, month, "40000");
		UUID next = saveSettlement(seller, month.plusMonths(1), "7000");
		LocalDate today = LocalDate.now(SEOUL);
		Instant now = Instant.now();

		String partialMonth = month.minusMonths(1).toString();
		assertThat(jobs.startRequestedJob("transfer", partialMonth, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		assertThat(jobs.startRequestedJob("transfer-parallel", partialMonth, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		assertThat(count("payout_items", "1 = 1")).isZero();
		assertThat(jdbc.queryForObject("""
			SELECT amount FROM settlement_offsets WHERE debt_settlement_id = ? AND credit_settlement_id = ?
			""", BigDecimal.class, negative, partial)).isEqualByComparingTo("20000");
		assertThat(jdbc.queryForObject("SELECT payout_amount FROM settlement_offset_results WHERE settlement_id = ?",
			BigDecimal.class, partial)).isEqualByComparingTo("0");
		assertThat(settlements.findById(partial).orElseThrow().getStatus()).isEqualTo(SettlementStatus.CREATED);

		jdbc.update("INSERT INTO settlement_payout_destinations (seller_id, destination, enabled) VALUES (?, ?, TRUE)",
			seller, destination);
		offsets.apply(MONTH, List.of(current));
		UUID batch = preparation.prepare(MONTH, today, provider.scope(), List.of(current));
		Claim claim = lifecycle.claimSend(batch, provider.scope(), now, false);
		String reference = jdbc.queryForObject("SELECT ref_payout_id FROM payout_items WHERE batch_id = ?", String.class, batch);
		assertThat(jdbc.queryForObject("SELECT amount FROM payout_items WHERE batch_id = ?", BigDecimal.class, batch))
			.isEqualByComparingTo("10000");
		assertThat(jdbc.queryForObject("SELECT payout_amount FROM settlement_offset_results WHERE settlement_id = ?",
			BigDecimal.class, current)).isEqualByComparingTo("10000");
		assertThat(jdbc.queryForObject("""
			SELECT amount FROM settlement_offsets WHERE debt_settlement_id = ? AND credit_settlement_id = ?
			""", BigDecimal.class, negative, current)).isEqualByComparingTo("30000");
		assertThat(count("settlement_offsets", "1 = 1")).isEqualTo(2);

		lifecycle.completeSubmission(claim, Submission.uncertain("RESPONSE_TIMEOUT", Duration.ZERO, true), now);
		assertThat(preparation.prepare(month.plusMonths(1).toString(), today, provider.scope(), List.of(next)))
			.isNull();
		assertThat(settlements.findById(negative).orElseThrow().getStatus()).isEqualTo(SettlementStatus.CREATED);
		PayoutObservation paid = new PayoutObservation("provider-" + seller.toString().substring(0, 8), reference,
			destination, today, "KRW", new BigDecimal("10000"), Status.SUCCEEDED, "COMPLETED", null);
		assertThat(observations.observe(provider.scope(), paid, now)).isEqualTo(Result.APPLIED);

		assertThat(settlements.findAllById(List.of(negative, partial)))
			.allMatch(row -> row.getStatus() == SettlementStatus.CREATED);
		assertThat(settlements.findById(current).orElseThrow().getStatus()).isEqualTo(SettlementStatus.COMPLETED);
		assertThat(settlements.findById(current).orElseThrow().getSettlementAmount()).isEqualByComparingTo("40000");
		assertThat(settlements.findById(negative).orElseThrow().getTransferredAt()).isNull();
		assertThat(preparation.prepare(month.plusMonths(1).toString(), today, provider.scope(), List.of(next)))
			.isNotNull();
		assertThat(jdbc.queryForObject("SELECT amount FROM payout_items WHERE settlement_id = ?", BigDecimal.class, next))
			.isEqualByComparingTo("7000");
		assertThat(count("settlement_offset_results", "1 = 1")).isEqualTo(2);
	}

	@Test
	void updatesOneResultWhenAdditionalDebtIsOffsetBeforePayout() {
		UUID seller = UUID.randomUUID();
		YearMonth month = YearMonth.parse(MONTH);
		UUID current = saveSettlement(seller, month, "10000");
		saveSettlement(seller, month.minusMonths(1), "-3000");

		offsets.apply(MONTH, List.of(current));
		saveSettlement(seller, month.minusMonths(2), "-2000");
		offsets.apply(MONTH, List.of(current));
		offsets.apply(MONTH, List.of(current));

		assertThat(count("settlement_offsets", "1 = 1")).isEqualTo(2);
		assertThat(jdbc.queryForList("SELECT payout_amount FROM settlement_offset_results", BigDecimal.class))
			.containsExactly(new BigDecimal("5000.00"));
		assertThat(settlements.findById(current).orElseThrow().getSettlementAmount()).isEqualByComparingTo("10000");
	}

	@Test
	void rollsBackFailedPayoutPreparationWithoutUndoingTheOffsetStep() {
		UUID seller = UUID.randomUUID();
		YearMonth month = YearMonth.parse(MONTH);
		UUID earlier = saveSettlement(seller, month.minusMonths(1), "-3000");
		UUID current = saveSettlement(seller, month, "10000");
		jdbc.update("INSERT INTO settlement_payout_destinations (seller_id, destination, enabled) VALUES (?, ?, TRUE)",
			seller, "destination-" + seller);
		offsets.apply(MONTH, List.of(current));

		doAnswer(invocation -> (int)invocation.callRealMethod() - 1)
			.when(preparationJdbc).updateSettlements(anyList(), eq(SettlementStatus.CREATED),
				eq(SettlementStatus.PENDING), any(LocalDateTime.class));

		assertThatThrownBy(() -> preparation.prepare(MONTH, LocalDate.now(SEOUL), provider.scope(), List.of(current)))
			.isInstanceOfSatisfying(BusinessException.class, e ->
				assertThat(e.getErrorCode()).isEqualTo(SettlementErrorCode.SETTLEMENT_TRANSFER_NOT_ALLOWED));
		assertThat(count("payout_batches", "1 = 1")).isZero();
		assertThat(count("payout_items", "1 = 1")).isZero();
		assertThat(count("settlement_offsets", "1 = 1")).isEqualTo(1);
		assertThat(settlements.findAllById(List.of(earlier, current))).allSatisfy(settlement -> {
			assertThat(settlement.getStatus()).isEqualTo(SettlementStatus.CREATED);
			assertThat(settlement.getTransferOperationId()).isNull();
		});
	}

	@Test
	void definitiveRejectionKeepsTheOffsetAndTheRetryUsesTheSameAmount() {
		UUID seller = UUID.randomUUID();
		jdbc.update("INSERT INTO settlement_payout_destinations (seller_id, destination, enabled) VALUES (?, ?, TRUE)",
			seller, "destination-" + seller);
		YearMonth month = YearMonth.parse(MONTH);
		UUID negative = saveSettlement(seller, month.minusMonths(1), "-30000");
		UUID failed = saveSettlement(seller, month, "40000");
		UUID later = saveSettlement(seller, month.plusMonths(1), "50000");
		Instant now = Instant.now();
		LocalDate today = LocalDate.now(SEOUL);
		offsets.apply(MONTH, List.of(failed));
		UUID batch = preparation.prepare(MONTH, today, provider.scope(), List.of(failed));
		Claim claim = lifecycle.claimSend(batch, provider.scope(), now, false);

		lifecycle.completeSubmission(claim,
			new Submission(Submission.Outcome.REJECTED, List.of(), "INVALID_SELLER_INFO", Duration.ZERO, false), now);

		assertThat(settlements.findById(failed).orElseThrow().getStatus()).isEqualTo(SettlementStatus.FAILED);
		assertThat(settlements.findById(negative).orElseThrow().getStatus()).isEqualTo(SettlementStatus.CREATED);
		offsets.apply(month.plusMonths(1).toString(), List.of(later));
		assertThat(preparation.prepare(month.plusMonths(1).toString(), today, provider.scope(), List.of(later)))
			.isNotNull();
		assertThat(jdbc.queryForObject("SELECT amount FROM payout_items WHERE settlement_id = ?", BigDecimal.class, later))
			.isEqualByComparingTo("50000");

		jdbc.update("UPDATE settlements SET status = 'CREATED', transfer_operation_id = NULL WHERE id = ?", failed);
		jdbc.update("UPDATE payout_items SET retry_approved = TRUE WHERE settlement_id = ?", failed);
		offsets.apply(MONTH, List.of(failed));
		assertThat(preparation.prepare(MONTH, today, provider.scope(), List.of(failed))).isNotNull();
		assertThat(jdbc.queryForList("""
			SELECT amount FROM payout_items WHERE settlement_id = ? ORDER BY attempt_no
			""", BigDecimal.class, failed)).containsExactly(new BigDecimal("10000.00"), new BigDecimal("10000.00"));
		assertThat(count("settlement_offsets", "1 = 1")).isEqualTo(1);
	}

	@Test
	void offsetFailurePreventsTheSendStepFromStarting() {
		UUID seller = UUID.randomUUID();
		YearMonth month = YearMonth.parse(MONTH);
		saveSettlement(seller, month.minusMonths(1), "-3000");
		saveSettlement(seller, month, "10000");
		jdbc.update("INSERT INTO settlement_payout_destinations (seller_id, destination, enabled) VALUES (?, ?, TRUE)",
			seller, "destination-" + seller);
		doThrow(new CannotAcquireLockException("offset result save failed")).when(offsetJdbc).saveResults(anyList());

		assertThat(jobs.startRequestedJob("transfer", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.FAILED);
		assertThat(count("settlement_offsets", "1 = 1")).isZero();
		assertThat(count("settlement_offset_results", "1 = 1")).isZero();
		assertThat(count("payout_items", "1 = 1")).isZero();
		verify(provider, never()).submit(anyString(), anyString());
	}

	@Test
	void signedInboxEvidenceCanFinalizeBeforeTheOriginalPostResultIsSaved() throws Exception {
		UUID settlement = eligible("destination-" + UUID.randomUUID());
		Instant now = Instant.now();
		UUID batch = preparation.prepare(MONTH, LocalDate.now(SEOUL), provider.scope(), List.of(settlement));
		Claim original = lifecycle.claimSend(batch, provider.scope(), now, false);
		String reference = jdbc.queryForObject("SELECT ref_payout_id FROM payout_items", String.class);
		String destination = jdbc.queryForObject("SELECT destination FROM payout_items", String.class);
		PayoutResponse evidence = new PayoutResponse("provider-" + reference.substring(0, 20), reference, destination,
			"EXPRESS", LocalDate.now(SEOUL), new PayoutAmount("KRW", new BigDecimal("10000")), "COMPLETED", null, null);
		PayoutWebhook event = new PayoutWebhook("payout.changed", UUID.randomUUID().toString(), OffsetDateTime.now(),
			"2022-11-16", "payout", evidence);
		jdbc.update("""
			INSERT INTO payout_webhook_inbox (event_id, payload, received_at, next_retry_at, attempt_count)
			VALUES (?, ?, ?, ?, 0)
			""", event.eventId(), json.writeValueAsString(event), now, now);

		assertThat(jobs.startRequestedJob("transfer-reconcile", MONTH, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		lifecycle.completeSubmission(original, Submission.uncertain("RESPONSE_TIMEOUT", Duration.ZERO, true), Instant.now());
		assertThat(count("payout_webhook_inbox", "processed_at IS NOT NULL")).isEqualTo(1);
		assertThat(count("payout_batches", "status = 'ACCEPTED'")).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT status FROM settlements WHERE id = ?", String.class, settlement))
			.isEqualTo("COMPLETED");
		assertThat(jdbc.queryForList("""
			SELECT next_status FROM payout_status_history WHERE event_id = ?
			""", String.class, event.eventId())).containsExactly("SUCCEEDED");
	}

	@Test
	void aLateProcessingWebhookDoesNotReopenAFailedAttemptOrWriteHistory() throws Exception {
		UUID settlement = eligible("destination-" + UUID.randomUUID());
		Instant now = Instant.now();
		LocalDate date = now.atZone(SEOUL).toLocalDate();
		UUID batch = preparation.prepare(MONTH, date, provider.scope(), List.of(settlement));
		lifecycle.claimSend(batch, provider.scope(), now, false);
		PayoutObservation payout = receiptFor(settlement, "failed-payout-id", date);

		String failedEvent = enqueueWebhook(payout, "FAILED", now, now);
		webhooks.process();
		String lateEvent = enqueueWebhook(payout, "IN_PROGRESS", now.minusSeconds(10), Instant.now());
		webhooks.process();

		assertThat(count("payout_items", "status = 'FAILED'")).isEqualTo(1);
		assertThat(settlements.findById(settlement).orElseThrow().getStatus()).isEqualTo(SettlementStatus.FAILED);
		assertThat(jdbc.queryForList("""
			SELECT next_status
			FROM payout_status_history
			WHERE event_id = ? OR event_id = ?
			ORDER BY id
			""", String.class, failedEvent, lateEvent)).containsExactly("FAILED");
		assertThat(count("payout_webhook_inbox", "processed_at IS NOT NULL")).isEqualTo(2);
	}

	private String enqueueWebhook(PayoutObservation payout, String status, Instant occurredAt, Instant receivedAt)
		throws Exception {
		PayoutResponse result = new PayoutResponse(payout.id(), payout.refPayoutId(), payout.destination(),
			"EXPRESS", payout.payoutDate(), new PayoutAmount(payout.currency(), payout.amount()), status, null, null);
		PayoutWebhook event = new PayoutWebhook("payout.changed", UUID.randomUUID().toString(),
			occurredAt.atZone(SEOUL).toOffsetDateTime(), "2022-11-16", "payout", result);
		jdbc.update("""
			INSERT INTO payout_webhook_inbox (event_id, payload, received_at, next_retry_at, attempt_count)
			VALUES (?, ?, ?, ?, 0)
			""", event.eventId(), json.writeValueAsString(event), receivedAt, receivedAt);
		return event.eventId();
	}

	@Test
	void auditDoesNotRecordMissingPayoutsFromAnIncompleteDay() {
		LocalDate date = YearMonth.parse(MONTH).atDay(1);
		PayoutObservation remote = new PayoutObservation("remote-id", "remote-reference", "destination",
			date, "KRW", BigDecimal.TEN, Status.SUCCEEDED, "COMPLETED", null);
		doReturn(new Page(true, 1, "remote-id", List.of(remote))).when(provider).list(eq(date), eq(date), isNull(), eq(1000));
		doThrow(new PayoutLookupException(PayoutErrorCode.PAYOUT_LOOKUP_FAILED, Duration.ofSeconds(1), null)).when(provider).list(date, date, "remote-id", 1000);
		assertThat(jobs.startRequestedJob("transfer-audit", MONTH, UUID.randomUUID()).getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(count("payout_reconciliation_findings", "1 = 1")).isZero();
		verify(provider, never()).submit(anyString(), anyString());
	}

	private UUID eligible(String destination) {
		UUID seller = UUID.randomUUID();
		UUID id = saveSettlement(seller, YearMonth.parse(MONTH), "10000");
		jdbc.update("INSERT INTO settlement_payout_destinations (seller_id, destination, enabled) VALUES (?, ?, TRUE)",
			seller, destination);
		return id;
	}

	private PayoutObservation receiptFor(UUID settlementId, String providerId, LocalDate date) {
		return jdbc.queryForObject("""
			SELECT ref_payout_id, destination, currency, amount FROM payout_items WHERE settlement_id = ?
			""", (row, index) -> new PayoutObservation(providerId, row.getString("ref_payout_id"),
				row.getString("destination"), date, row.getString("currency"), row.getBigDecimal("amount"),
				Status.ACCEPTED, "REQUESTED", null), settlementId);
	}

	private UUID saveSettlement(UUID seller, YearMonth month, String value) {
		BigDecimal amount = new BigDecimal(value);
		return settlements.saveAndFlush(Settlement.createCalculated(seller, month.toString(),
			amount, BigDecimal.ZERO, BigDecimal.ZERO, amount)).getId();
	}

	private int count(String table, String where) {
		return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + where, Integer.class);
	}
}
