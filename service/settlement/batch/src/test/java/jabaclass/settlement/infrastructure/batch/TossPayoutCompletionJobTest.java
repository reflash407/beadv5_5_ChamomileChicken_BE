package jabaclass.settlement.infrastructure.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.payout.contract.PayoutRequest;
import jabaclass.settlement.application.port.external.PayoutPort.Submission;
import jabaclass.settlement.domain.model.payout.PayoutItem.Status;
import jabaclass.settlement.domain.model.payout.PayoutObservation;
import jabaclass.settlement.application.service.payout.PayoutPreparationService;
import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher;
import jabaclass.settlement.infrastructure.client.payout.TossPayoutClient;
import jabaclass.settlement.infrastructure.persistence.SettlementJpaRepository;

@SpringBootTest(properties = {
	"spring.datasource.url=jdbc:h2:mem:toss-payout-completion;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
	"settlement.batch.payout.parallelism=2",
	"clients.payout.api-key=mock_payout_key",
	"clients.payout.security-key=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
	"settlement.batch.payout.request-interval-ms=0"
})
@ActiveProfiles({"test", "payout-completion-order"})
class TossPayoutCompletionJobTest {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final String SCOPE = "completion-order-test";

	@Autowired
	private JdbcTemplate jdbc;
	@Autowired
	private SettlementJpaRepository settlements;
	@Autowired
	private PayoutPreparationService preparation;
	@Autowired
	private SettlementBatchJobLauncher jobs;
	@Autowired
	private ObjectMapper json;
	@MockitoSpyBean
	private TossPayoutClient provider;

	@Test
	void writesTheFastResponseAndStartsAnotherRequestWhileTheFirstRequestWaits() {
		LocalDate date = LocalDate.now(SEOUL);
		String month = YearMonth.from(date).minusMonths(1).toString();
		doReturn(SCOPE).when(provider).scope();
		for (int index = 0; index < 3; index++) {
			UUID seller = UUID.randomUUID();
			BigDecimal amount = new BigDecimal("10000");
			Settlement settlement = settlements.saveAndFlush(Settlement.createCalculated(seller, month, amount,
				BigDecimal.ZERO, BigDecimal.ZERO, amount));
			jdbc.update("INSERT INTO settlement_payout_destinations (seller_id, destination, enabled) VALUES (?, ?, true)",
				seller, "destination-" + seller);
			preparation.prepare(month, date, SCOPE, List.of(settlement.getId()));
		}
		List<String> keys = jdbc.queryForList("SELECT idempotency_key FROM payout_batches ORDER BY id", String.class);
		assertThat(keys).hasSize(3);
		CountDownLatch thirdRequestStarted = new CountDownLatch(1);
		doAnswer(invocation -> {
			assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
			String key = invocation.getArgument(1);
			if (keys.getFirst().equals(key)) {
				assertThat(thirdRequestStarted.await(5, TimeUnit.SECONDS)).isTrue();
			}
			if (keys.getLast().equals(key)) {
				assertThat(jdbc.queryForObject("SELECT status FROM payout_batches WHERE idempotency_key = ?",
					String.class, keys.get(1))).isEqualTo("ACCEPTED");
				thirdRequestStarted.countDown();
			}
			List<PayoutRequest> input = json.readValue(invocation.<String>getArgument(0), new TypeReference<>() {});
			PayoutRequest item = input.getFirst();
			PayoutObservation response = new PayoutObservation(
				item.refPayoutId().replace("-", ""), item.refPayoutId(), item.destination(),
				date, item.amount().currency(), item.amount().value(), Status.ACCEPTED, "REQUESTED", null
			);
			return new Submission(Submission.Outcome.ACCEPTED, List.of(response), null, Duration.ZERO, false);
		}).when(provider).submit(anyString(), anyString());

		assertThat(jobs.startRequestedJob("transfer-parallel", month, UUID.randomUUID()).getStatus())
			.isEqualTo(BatchStatus.COMPLETED);
		assertThat(jdbc.queryForList("SELECT status FROM payout_batches", String.class)).containsOnly("ACCEPTED");
	}
}
