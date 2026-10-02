package jabaclass.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.web.client.ResourceAccessException;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.payment.application.port.external.GatewayCancellationResult;
import jabaclass.payment.application.port.external.GatewayPaymentResult;
import jabaclass.payment.application.port.external.OrderPort;
import jabaclass.payment.application.port.external.PaymentEventPort;
import jabaclass.payment.application.port.external.PaymentGatewayPort;
import jabaclass.payment.application.service.PaymentReconciliationService;
import jabaclass.payment.application.service.PaymentCancellationService;
import jabaclass.payment.application.service.PaymentService;
import jabaclass.payment.application.service.handler.PaymentConfirmHandler;
import jabaclass.payment.application.service.handler.PaymentCancellationHandler;
import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentMethod;
import jabaclass.payment.domain.model.PaymentStatus;
import jabaclass.payment.domain.model.PaymentCancellation;
import jabaclass.payment.domain.model.PaymentCancellationStatus;
import jabaclass.payment.domain.repository.PaymentRepository;
import jabaclass.payment.domain.repository.PaymentCancellationRepository;
import jabaclass.payment.domain.repository.PaymentStatusHistory;
import jabaclass.payment.infrastructure.outbox.OutboxRepository;
import jabaclass.payment.infrastructure.outbox.PaymentEventAdapter;
import jabaclass.payment.presentation.dto.request.InternalRefundRequestDto;
import jabaclass.payment.presentation.dto.response.InternalRefundResponseDto;

@ExtendWith(MockitoExtension.class)
class PaymentRefundTest {
	@Mock
	PaymentRepository paymentRepository;
	@Mock
	PaymentCancellationRepository paymentCancellationRepository;
	@Mock
	PaymentGatewayPort gateway;
	@Mock
	OrderPort orderPort;
	@Mock
	OutboxRepository outboxRepository;
	@Mock
	PaymentConfirmHandler confirmHandler;
	@Mock
	PaymentStatusHistory history;
	PaymentService service;

	@BeforeEach
	void setUp() {
		PaymentEventPort events = new PaymentEventAdapter(outboxRepository,
			new ObjectMapper().findAndRegisterModules());
		PaymentCancellationHandler handler = new PaymentCancellationHandler(
			paymentRepository, paymentCancellationRepository, events, history);
		service = new PaymentService(
			paymentRepository,
			gateway,
			orderPort,
			events,
			confirmHandler,
			new PaymentCancellationService(paymentRepository, gateway, handler),
			new PaymentReconciliationService(paymentRepository, gateway, confirmHandler),
			history
		);
	}

	@Test
	void cancellationCreatesRefundInPaymentServiceAndCallsPgWithRefundId() {
		UUID orderId = UUID.randomUUID();
		UUID cancellationId = UUID.randomUUID();
		Payment payment = paidPayment(orderId, new BigDecimal("10000"));
		AtomicReference<PaymentCancellation> stored = stubCancellationStorage(orderId);
		given(gateway.lookup("key")).willAnswer(invocation -> gatewayResult(payment, stored.get()));

		InternalRefundResponseDto result =
			service.cancel(
				new InternalRefundRequestDto(
					orderId,
					payment.getId(),
					new BigDecimal("8000"),
					cancellationId
				));

		assertThat(result.refundId()).isEqualTo(stored.get().getId());
		assertThat(stored.get().getStatus()).isEqualTo(PaymentCancellationStatus.COMPLETED);
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
		InternalRefundResponseDto retry =
			service.cancel(
				new InternalRefundRequestDto(
					orderId,
					payment.getId(),
					new BigDecimal("8000"),
					cancellationId
				));
		assertThat(retry.refundId()).isEqualTo(result.refundId());
		then(gateway).should().refund("key", 8000, stored.get().getId().toString());
		then(outboxRepository).should().save(org.mockito.ArgumentMatchers.argThat(e ->
			e.getEventType() == jabaclass.payment.infrastructure.outbox.EventType.PAYMENT_REFUND_COMPLETED
				&& e.getPayload().contains(cancellationId.toString())
				&& e.getPayload().contains("8000")
				&& !e.getPayload().contains("deposit")));
	}

	@Test
	void zeroPgCancellationCreatesRefundWithoutPgCall() {
		UUID orderId = UUID.randomUUID();
		UUID cancellationId = UUID.randomUUID();
		Payment payment = paidPayment(orderId, BigDecimal.ZERO);
		AtomicReference<PaymentCancellation> stored = stubCancellationStorage(orderId);

		InternalRefundResponseDto result =
			service.cancel(
				new InternalRefundRequestDto(
					orderId,
					payment.getId(),
					BigDecimal.ZERO,
					cancellationId
				));

		assertThat(result.refundId()).isEqualTo(stored.get().getId());
		assertThat(stored.get().getStatus()).isEqualTo(PaymentCancellationStatus.COMPLETED);
		then(gateway).shouldHaveNoInteractions();
		then(outboxRepository).should().save(org.mockito.ArgumentMatchers.argThat(e ->
			e.getEventType() == jabaclass.payment.infrastructure.outbox.EventType.PAYMENT_REFUND_COMPLETED));
	}

	@Test
	void lostResponseWithNoObservedCancellationReplaysTheSameRequest() {
		UUID orderId = UUID.randomUUID();
		BigDecimal amount = new BigDecimal("8000");
		Payment payment = paidPayment(orderId, new BigDecimal("10000"));
		AtomicReference<PaymentCancellation> stored = stubCancellationStorage(orderId);
		InternalRefundRequestDto request = new InternalRefundRequestDto(
			orderId, payment.getId(), amount, UUID.randomUUID()
		);
		willThrow(new ResourceAccessException("response lost")).willDoNothing()
			.given(gateway).refund(anyString(), anyInt(), anyString());
		given(gateway.lookup("key"))
			.willReturn(gatewayResult(payment, null))
			.willAnswer(invocation -> gatewayResult(payment, stored.get()));

		InternalRefundResponseDto first = service.cancel(request);
		InternalRefundResponseDto resumed = service.cancel(request);

		assertThat(first.status()).isEqualTo("UNKNOWN");
		assertThat(resumed.refundId()).isEqualTo(first.refundId());
		assertThat(stored.get().getStatus()).isEqualTo(PaymentCancellationStatus.COMPLETED);
		then(gateway).should(times(2)).refund("key", 8000, first.refundId().toString());
	}

	@ParameterizedTest
	@EnumSource(value = PaymentCancellationStatus.class, names = {"PENDING", "UNKNOWN"})
	void expiredCancellationLooksUpWithoutSendingAnotherPost(PaymentCancellationStatus status) {
		UUID orderId = UUID.randomUUID();
		Payment payment = paidPayment(orderId, new BigDecimal("10000"));
		UUID orderRefundId = UUID.randomUUID();
		PaymentCancellation cancellation = PaymentCancellation.create(
			orderId, payment.getId(), new BigDecimal("8000")
		);
		cancellation.linkOrderRefund(orderRefundId);
		ReflectionTestUtils.setField(cancellation, "status", status);
		ReflectionTestUtils.setField(cancellation, "sendUntil", Instant.now().minusSeconds(1));
		stubCancellationLookup(orderId, new AtomicReference<>(cancellation));
		InternalRefundRequestDto request = new InternalRefundRequestDto(
			orderId, payment.getId(), cancellation.getPgRefundAmount(), orderRefundId
		);
		given(gateway.lookup("key"))
			.willReturn(gatewayResult(payment, null), gatewayResult(payment, cancellation));

		assertThat(service.cancel(request).status()).isEqualTo("UNKNOWN");
		assertThat(service.cancel(request).refundId()).isEqualTo(cancellation.getId());

		assertThat(cancellation.getStatus()).isEqualTo(PaymentCancellationStatus.COMPLETED);
		then(gateway).should(times(2)).lookup("key");
		then(gateway).should(never()).refund(anyString(), anyInt(), anyString());
	}

	private GatewayPaymentResult gatewayResult(Payment payment, PaymentCancellation cancellation) {
		List<GatewayCancellationResult> cancellations = cancellation == null ? List.of() : List.of(
			new GatewayCancellationResult(
				"pg-cancel", "order refund:" + cancellation.getId(), "DONE",
				cancellation.getPgRefundAmount(), LocalDateTime.now()
			)
		);
		return new GatewayPaymentResult(
			payment.getOrderId().toString(), "key", "PARTIAL_CANCELED",
			payment.getPgAmount(), LocalDateTime.now(), cancellations
		);
	}

	private Payment paidPayment(UUID orderId, BigDecimal amount) {
		Payment payment =
			Payment.create(orderId, amount.signum() == 0 ? null : PaymentMethod.TOSS, amount);
		ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
		if (amount.signum() > 0) {
			payment.markDone("key");
		}
		given(paymentRepository.findById(payment.getId())).willReturn(Optional.of(payment));
		given(paymentRepository.findByIdForUpdate(payment.getId()))
			.willReturn(Optional.of(payment));
		return payment;
	}

	private AtomicReference<PaymentCancellation> stubCancellationStorage(UUID orderId) {
		AtomicReference<PaymentCancellation> stored = new AtomicReference<>();
		stubCancellationLookup(orderId, stored);
		given(paymentCancellationRepository.save(org.mockito.ArgumentMatchers.any(PaymentCancellation.class)))
			.willAnswer(
				invocation -> {
					PaymentCancellation refund = invocation.getArgument(0);
					stored.set(refund);
					return refund;
				});
		return stored;
	}

	private void stubCancellationLookup(UUID orderId, AtomicReference<PaymentCancellation> stored) {
		given(paymentCancellationRepository.findByOrderId(orderId))
			.willAnswer(invocation -> Optional.ofNullable(stored.get()));
		given(paymentCancellationRepository.findById(org.mockito.ArgumentMatchers.any(UUID.class)))
			.willAnswer(invocation -> Optional.ofNullable(stored.get()));
	}
}
