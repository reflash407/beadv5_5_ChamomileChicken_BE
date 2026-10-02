package jabaclass.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.payment.application.service.handler.PaymentCancellationHandler;
import jabaclass.payment.application.service.handler.PaymentConfirmHandler;
import jabaclass.payment.common.error.PaymentException;
import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentMethod;
import jabaclass.payment.domain.model.PaymentStatus;
import jabaclass.payment.domain.model.PaymentCancellation;
import jabaclass.payment.domain.model.PaymentCancellationStatus;
import jabaclass.payment.domain.model.PaymentStatusChange.Reason;
import jabaclass.payment.domain.repository.PaymentRepository;
import jabaclass.payment.infrastructure.kafka.PaymentRefundCompletedEvent;
import jabaclass.payment.infrastructure.outbox.OutboxRepository;
import jabaclass.payment.infrastructure.outbox.PaymentEventAdapter;
import jabaclass.payment.infrastructure.persistence.PaymentJpaRepository;
import jabaclass.payment.infrastructure.persistence.PaymentRepositoryAdapter;
import jabaclass.payment.infrastructure.persistence.PaymentCancellationJpaRepository;
import jabaclass.payment.infrastructure.persistence.PaymentCancellationRepositoryAdapter;
import jabaclass.payment.infrastructure.persistence.PaymentStatusHistoryJpaAdapter;

@SpringBootTest(
	classes = PaymentRefundEventPersistenceTest.App.class,
	webEnvironment = SpringBootTest.WebEnvironment.NONE,
	properties = {
		"spring.datasource.url=jdbc:h2:mem:refund-events;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
		"spring.jpa.hibernate.ddl-auto=create-drop",
		"spring.sql.init.mode=never"
	})
class PaymentRefundEventPersistenceTest {
	@Configuration
	@EnableAutoConfiguration
	@EnableJpaAuditing
	@EntityScan({"jabaclass.payment.domain.model", "jabaclass.payment.infrastructure.outbox"})
	@EnableJpaRepositories({"jabaclass.payment.infrastructure.persistence", "jabaclass.payment.infrastructure.outbox"})
	@Import({PaymentRepositoryAdapter.class, PaymentCancellationRepositoryAdapter.class, PaymentCancellationHandler.class,
		PaymentConfirmHandler.class, PaymentStatusHistoryJpaAdapter.class, PaymentEventAdapter.class})
	static class App {
		@Bean
		ObjectMapper objectMapper() {
			return new ObjectMapper().findAndRegisterModules();
		}
	}

	@Autowired
	PaymentJpaRepository payments;
	@Autowired
	PaymentRepository paymentRepository;
	@Autowired
	PaymentCancellationJpaRepository refunds;
	@Autowired
	OutboxRepository outbox;
	@Autowired
	PaymentCancellationHandler handler;
	@Autowired
	PaymentConfirmHandler approvals;
	@Autowired
	JdbcTemplate jdbc;
	@MockitoSpyBean
	ObjectMapper mapper;

	@BeforeEach
	void clear() {
		jdbc.update("DELETE FROM payment_status_history");
		outbox.deleteAllInBatch();
		refunds.deleteAllInBatch();
		payments.deleteAllInBatch();
	}

	@Test
	void orderLookupIncludesExpiredPaymentSoItCannotBePreparedAgain() {
		UUID orderId = UUID.randomUUID();
		Payment expired = payments.saveAndFlush(Payment.expired(orderId, BigDecimal.ZERO, Instant.now()));

		Payment found = paymentRepository.findByOrderId(orderId).orElseThrow();
		assertThat(found.getId()).isEqualTo(expired.getId());
		assertThat(found.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
	}

	@Test
	void oneOrderCannotOwnTwoPaymentsAndLookupKeepsTheOriginal() {
		UUID orderId = UUID.randomUUID();
		Payment original = payments.saveAndFlush(Payment.create(orderId, null, BigDecimal.ZERO));

		assertThatThrownBy(() -> payments.saveAndFlush(Payment.create(orderId, null, BigDecimal.ZERO)))
			.isInstanceOf(DataIntegrityViolationException.class);
		assertThat(paymentRepository.findByOrderId(orderId).orElseThrow().getId()).isEqualTo(original.getId());
	}

	@Test
	void approvalHistoryKeepsRealTransitionsAndIgnoresALateFailureAfterSuccess() {
		Payment payment = payments.saveAndFlush(Payment.create(UUID.randomUUID(), PaymentMethod.TOSS, BigDecimal.TEN));
		UUID paymentId = payment.getId();

		approvals.beginConfirm(paymentId, "key");
		approvals.beginConfirm(paymentId, "key");
		approvals.unknown(paymentId, Reason.APPROVAL_RESPONSE_UNCERTAIN);
		approvals.confirmed(paymentId, "key", LocalDateTime.now());
		approvals.onFailure(paymentId, "EXPIRED");

		assertThat(payments.findById(paymentId).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PAID);
		assertThat(jdbc.queryForList("""
			SELECT previous_status || '->' || next_status
			FROM payment_status_history
			WHERE payment_id = ?
			ORDER BY id
			""", String.class, paymentId)).containsExactly("READY->CONFIRMING", "CONFIRMING->UNKNOWN", "UNKNOWN->PAID");
		assertThat(outbox.count()).isEqualTo(1);
	}

	@Test
	void aFailedApprovalCannotBeReopened() {
		Payment payment = payments.saveAndFlush(Payment.create(UUID.randomUUID(), PaymentMethod.TOSS, BigDecimal.TEN));
		UUID paymentId = payment.getId();

		approvals.beginConfirm(paymentId, "key");
		approvals.onFailure(paymentId, "ABORTED");

		assertThatThrownBy(() -> approvals.beginConfirm(paymentId, "key")).isInstanceOf(PaymentException.class);
		assertThat(payments.findById(paymentId).orElseThrow().getStatus()).isEqualTo(PaymentStatus.FAILED);
		assertThat(jdbc.queryForList("""
			SELECT next_status FROM payment_status_history WHERE payment_id = ? ORDER BY id
			""", String.class, paymentId)).containsExactly("CONFIRMING", "FAILED");
	}

	@ParameterizedTest
	@ValueSource(strings = {"0", "7000"})
	void refundCompletionAndEventCommitTogetherAndRetryDoesNotPublishTwice(String value) throws Exception {
		BigDecimal amount = new BigDecimal(value);
		Payment payment = Payment.create(UUID.randomUUID(), amount.signum() == 0 ? null : PaymentMethod.TOSS, amount);
		if (amount.signum() > 0) {
			payment.markDone("key");
		}
		payment = payments.saveAndFlush(payment);
		UUID cancellationId = UUID.randomUUID();
		PaymentCancellation refund = handler.prepare(
			payment.getOrderId(),
			payment.getId(),
			amount,
			cancellationId
		);
		handler.unknown(payment.getId(), refund.getId(), "response lost");
		handler.complete(
			payment.getId(),
			refund.getId(),
			LocalDateTime.now(),
			"transaction"
		);
		handler.unknown(payment.getId(), refund.getId(), "late timeout");
		handler.complete(
			payment.getId(),
			refund.getId(),
			LocalDateTime.now(),
			"transaction"
		);
		assertThat(payments.findById(payment.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.CANCELLED);
		assertThat(refunds.findById(refund.getId()).orElseThrow().getStatus()).isEqualTo(PaymentCancellationStatus.COMPLETED);
		assertThat(outbox.findAll()).hasSize(1);
		assertThat(jdbc.queryForList("""
			SELECT next_status
			FROM payment_status_history
			WHERE cancellation_id = ?
			ORDER BY id
			""", String.class, refund.getId())).containsExactly("PENDING", "UNKNOWN", "COMPLETED");
		assertThat(jdbc.queryForList("""
			SELECT next_status
			FROM payment_status_history
			WHERE payment_id = ? AND cancellation_id IS NULL
			""", String.class, payment.getId())).containsExactly("CANCELLED");
		PaymentRefundCompletedEvent event = mapper.readValue(outbox.findAll().getFirst().getPayload(),
			PaymentRefundCompletedEvent.class);
		assertThat(event.orderId()).isEqualTo(payment.getOrderId());
		assertThat(event.cancellationId()).isEqualTo(cancellationId);
		assertThat(event.pgRefundAmount()).isEqualByComparingTo(amount);
	}

	@Test
	void eventSerializationFailureRollsBackRefundAndPaymentCompletion() throws Exception {
		Payment payment = payments.saveAndFlush(Payment.create(UUID.randomUUID(), null, BigDecimal.ZERO));
		PaymentCancellation refund = handler.prepare(
			payment.getOrderId(),
			payment.getId(),
			BigDecimal.ZERO,
			UUID.randomUUID()
		);
		doThrow(new JsonProcessingException("serialization failed") {
		})
			.when(mapper).writeValueAsString(any(PaymentRefundCompletedEvent.class));
		assertThatThrownBy(() -> handler.onSuccess(payment.getId(), refund.getId()))
			.isInstanceOf(IllegalStateException.class);
		assertThat(payments.findById(payment.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PAID);
		assertThat(refunds.findById(refund.getId()).orElseThrow().getStatus()).isEqualTo(PaymentCancellationStatus.PENDING);
		assertThat(outbox.count()).isZero();
		assertThat(jdbc.queryForList(
			"SELECT next_status FROM payment_status_history WHERE payment_id = ?", String.class, payment.getId()))
			.containsExactly("PENDING");
	}
}
