package jabaclass.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.payment.application.port.external.GatewayPaymentResult;
import jabaclass.payment.application.port.external.OrderPort;
import jabaclass.payment.application.port.external.PaymentEventPort;
import jabaclass.payment.application.port.external.PaymentGatewayPort;
import jabaclass.payment.application.service.PaymentReconciliationService;
import jabaclass.payment.application.service.PaymentCancellationService;
import jabaclass.payment.application.service.PaymentService;
import jabaclass.payment.application.service.handler.PaymentConfirmHandler;
import jabaclass.payment.application.service.handler.PaymentCancellationHandler;
import jabaclass.payment.common.auth.CurrentUserArgumentResolver;
import jabaclass.payment.common.error.CommonErrorCode;
import jabaclass.payment.common.error.GlobalExceptionHandler;
import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentMethod;
import jabaclass.payment.domain.model.PaymentStatus;
import jabaclass.payment.domain.repository.PaymentRepository;
import jabaclass.payment.domain.repository.PaymentStatusHistory;
import jabaclass.payment.infrastructure.outbox.OutboxRepository;
import jabaclass.payment.infrastructure.outbox.PaymentEventAdapter;
import jabaclass.payment.presentation.controller.PaymentController;
import jabaclass.payment.presentation.dto.request.ConfirmPaymentRequestDto;
import jabaclass.payment.presentation.dto.request.PreparePaymentRequestDto;
import jabaclass.payment.presentation.dto.response.PaymentResponseDto;

class PaymentTest {
	PaymentRepository repository;
	PaymentGatewayPort gateway;
	OrderPort orders;
	OutboxRepository outbox;
	PaymentService service;
	AtomicReference<Payment> stored;

	@Test
	void missingUserHeaderReturnsCommonBadRequestResponse() throws Exception {
		MockMvcBuilders.standaloneSetup(new PaymentController(service))
			.setControllerAdvice(new GlobalExceptionHandler())
			.setCustomArgumentResolvers(new CurrentUserArgumentResolver())
			.build()
			.perform(post("/api/v1/payments/confirm")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.message").value(CommonErrorCode.INVALID_PARAMETER.getMessage()));
	}

	@BeforeEach
	void setup() {
		repository = mock(PaymentRepository.class);
		gateway = mock(PaymentGatewayPort.class);
		orders = mock(OrderPort.class);
		outbox = mock(OutboxRepository.class);
		stored = new AtomicReference<>();
		ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
		PaymentEventPort events = new PaymentEventAdapter(outbox, mapper);
		PaymentStatusHistory history = mock(PaymentStatusHistory.class);
		PaymentConfirmHandler confirmHandler = new PaymentConfirmHandler(repository, events, history);
		PaymentCancellationService refunds = new PaymentCancellationService(repository, gateway, mock(PaymentCancellationHandler.class));
		service = new PaymentService(
			repository,
			gateway,
			orders,
			events,
			confirmHandler,
			refunds,
			new PaymentReconciliationService(repository, gateway, confirmHandler),
			history
		);
		when(repository.findByOrderId(any())).thenAnswer(i -> Optional.ofNullable(stored.get()));
		when(repository.findById(any())).thenAnswer(i -> Optional.ofNullable(stored.get()));
		when(repository.findByIdForUpdate(any()))
			.thenAnswer(i -> Optional.ofNullable(stored.get()));
		when(repository.save(any()))
			.thenAnswer(
				i -> {
					Payment p = i.getArgument(0);
					ReflectionTestUtils.setField(p, "id", UUID.randomUUID());
					stored.set(p);
					return p;
				});
		when(orders.validateOrder(
			any(),
			any(),
			any(),
			any()
		)).thenReturn(true);
	}

	@Test
	void zeroPgPersistsPaidAndOutboxWithoutGateway() {
		UUID order = UUID.randomUUID();
		PaymentResponseDto result = service.create(new PreparePaymentRequestDto(order, BigDecimal.ZERO, null));
		assertThat(result.status()).isEqualTo(PaymentStatus.PAID);
		service.create(new PreparePaymentRequestDto(order, BigDecimal.ZERO, null));
		verify(outbox, times(1)).save(any());
		verifyNoInteractions(gateway);
	}

	@Test
	void confirmUsesPgFactAndActualApprovedAt() {
		UUID order = UUID.randomUUID();
		PaymentResponseDto response =
			service.create(
				new PreparePaymentRequestDto(
					order, new BigDecimal("7000"), PaymentMethod.TOSS));
		LocalDateTime approved = LocalDateTime.of(
			2026,
			3,
			1,
			0,
			0
		);
		when(gateway.lookup("key"))
			.thenReturn(
				new GatewayPaymentResult(
					order.toString(),
					"key",
					"DONE",
					new BigDecimal("7000"),
					approved,
					List.of()
				));
		PaymentResponseDto confirmed =
			service.confirm(
				UUID.randomUUID(), new ConfirmPaymentRequestDto(order, "key", 7000));
		assertThat(confirmed.paidAt()).isEqualTo(approved);
		assertThat(confirmed.status()).isEqualTo(PaymentStatus.PAID);
		service.reconcile(response.paymentId());
		verify(outbox, times(1)).save(any());
	}

	@Test
	void lostApprovalResponseStaysUnknownThenReconciles() {
		UUID order = UUID.randomUUID();
		PaymentResponseDto response =
			service.create(
				new PreparePaymentRequestDto(
					order, new BigDecimal("7000"), PaymentMethod.TOSS));
		doThrow(new RuntimeException("timeout")).when(gateway).confirm(any(), any(), anyInt());
		assertThatThrownBy(
			() ->
				service.confirm(
					UUID.randomUUID(),
					new ConfirmPaymentRequestDto(order, "key", 7000)))
			.isInstanceOf(jabaclass.payment.common.error.PaymentException.class);
		assertThat(stored.get().getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		verifyNoInteractions(outbox);
		when(gateway.lookup("key"))
			.thenReturn(
				new GatewayPaymentResult(
					order.toString(),
					"key",
					"DONE",
					new BigDecimal("7000"),
					LocalDateTime.now(),
					List.of()
				));
		service.reconcile(response.paymentId());
		assertThat(stored.get().getStatus()).isEqualTo(PaymentStatus.PAID);
	}

	@Test
	void amountMismatchNeverCallsPg() {
		UUID order = UUID.randomUUID();
		service.create(
			new PreparePaymentRequestDto(order, new BigDecimal("7000"), PaymentMethod.TOSS));
		assertThatThrownBy(
			() ->
				service.confirm(
					UUID.randomUUID(),
					new ConfirmPaymentRequestDto(order, "key", 6000)))
			.isInstanceOf(jabaclass.payment.common.error.PaymentException.class);
		verifyNoInteractions(gateway);
	}

	@Test
	void expiredCreationFencePreventsLatePrepare() {
		UUID order = UUID.randomUUID();
		Instant deadline = Instant.now().minusSeconds(1);
		service.closeOrder(new PreparePaymentRequestDto(
			order,
			BigDecimal.ZERO,
			null,
			deadline
		));
		assertThat(stored.get().getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThatThrownBy(
			() ->
				service.create(
					new PreparePaymentRequestDto(
						order,
						BigDecimal.ZERO,
						null,
						deadline
					)))
			.isInstanceOf(jabaclass.payment.common.error.PaymentException.class);
	}

	@Test
	void claimedApprovalCannotBeExpired() {
		Payment p =
			Payment.create(
				UUID.randomUUID(),
				PaymentMethod.TOSS,
				new BigDecimal("7000"),
				Instant.now().plusSeconds(60)
			);
		p.beginConfirm("key");
		assertThatThrownBy(p::expire)
			.isInstanceOf(jabaclass.payment.common.error.PaymentException.class);
		p.markUnknown();
		assertThatThrownBy(p::expire)
			.isInstanceOf(jabaclass.payment.common.error.PaymentException.class);
	}
}
