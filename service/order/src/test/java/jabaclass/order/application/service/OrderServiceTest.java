package jabaclass.order.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.order.common.error.BusinessException;
import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.application.dto.InternalRefundResponseDto;
import jabaclass.order.application.dto.PaymentPrepareResponseDto;
import jabaclass.order.application.dto.StockReservationSnapshot;
import jabaclass.order.application.exception.OrderResourceRejectedException;
import jabaclass.order.application.port.external.DepositHoldPort;
import jabaclass.order.application.port.external.DepositBalancePort;
import jabaclass.order.application.port.external.OrderEventPort;
import jabaclass.order.application.port.external.OrderEventReceiptPort;
import jabaclass.order.application.port.external.PaymentPort;
import jabaclass.order.application.port.external.ProductPricePort;
import jabaclass.order.application.port.external.StockReservationPort;
import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderRefund;
import jabaclass.order.domain.model.OrderPriceSnapshot;
import jabaclass.order.domain.model.OrderStatus;
import jabaclass.order.domain.repository.OrderRefundRepository;
import jabaclass.order.domain.repository.OrderRepository;
import jabaclass.order.infrastructure.idempotency.OrderEventReceiptAdapter;
import jabaclass.order.infrastructure.outbox.EventType;
import jabaclass.order.infrastructure.outbox.OrderEventAdapter;
import jabaclass.order.infrastructure.outbox.OutboxRepository;
import jabaclass.order.presentation.controller.OrderController;
import jabaclass.order.presentation.dto.request.CreateOrderRequestDto;
import jabaclass.order.presentation.dto.request.CheckoutQuoteRequestDto;
import jabaclass.order.presentation.dto.response.CheckoutQuoteResponseDto;
import jabaclass.order.presentation.dto.response.CreateOrderResponseDto;

class OrderServiceTest {
	OrderRepository orders;
	OrderRefundRepository cancellations;
	StockReservationPort stockReservations;
	ProductPricePort productPrices;
	DepositHoldPort depositHolds;
	PaymentPort payments;
	OutboxRepository outbox;
	OrderWorkflowStateService state;
	OrderWorkflowService workflow;
	OrderService service;
	OrderRefundService cancellationService;
	Map<UUID, Order> stored;
	Map<UUID, OrderRefund> canceled;
	UUID user, product, schedule, payment;

	@BeforeEach
	void setup() {
		orders = mock(OrderRepository.class);
		cancellations = mock(OrderRefundRepository.class);
		stockReservations = mock(StockReservationPort.class);
		productPrices = mock(ProductPricePort.class);
		depositHolds = mock(DepositHoldPort.class);
		payments = mock(PaymentPort.class);
		outbox = mock(OutboxRepository.class);
		stored = new HashMap<>();
		canceled = new HashMap<>();
		OrderEventPort events = new OrderEventAdapter(outbox, new ObjectMapper().findAndRegisterModules());
		OrderEventReceiptPort receipts = new OrderEventReceiptAdapter(
			mock(jabaclass.order.infrastructure.idempotency.ProcessedEventRepository.class));
		state = new OrderWorkflowStateService(orders, events, receipts);
		cancellationService = new OrderRefundService(
			orders,
			cancellations,
			events,
			receipts
		);
		workflow = new OrderWorkflowService(
			state,
			productPrices,
			stockReservations,
			depositHolds,
			payments,
			cancellationService
		);
		service = new OrderService(
			orders,
			state,
			workflow,
			cancellationService
		);
		user = UUID.randomUUID();
		product = UUID.randomUUID();
		schedule = UUID.randomUUID();
		payment = UUID.randomUUID();
		when(orders.save(any()))
			.thenAnswer(
				i -> {
					Order o = i.getArgument(0);
					if (o.getId() == null) {
						ReflectionTestUtils.setField(o, "id", UUID.randomUUID());
					}
					stored.put(o.getId(), o);
					return o;
				});
		when(orders.findById(any()))
			.thenAnswer(i -> Optional.ofNullable(stored.get(i.getArgument(0))));
		when(orders.findByIdForUpdate(any()))
			.thenAnswer(i -> Optional.ofNullable(stored.get(i.getArgument(0))));
		when(orders.findByUserIdAndRequestKey(any(), any()))
			.thenAnswer(
				i ->
					stored.values().stream()
						.filter(
							o ->
								o.getUserId().equals(i.getArgument(0))
									&& o.getRequestKey()
									.equals(i.getArgument(1)))
						.findFirst());
		when(cancellations.findByOrderId(any()))
			.thenAnswer(i -> Optional.ofNullable(canceled.get(i.getArgument(0))));
		when(cancellations.save(any()))
			.thenAnswer(
				i -> {
					OrderRefund c = i.getArgument(0);
					ReflectionTestUtils.setField(c, "id", UUID.randomUUID());
					canceled.put(c.getOrderId(), c);
					return c;
				});
		when(productPrices.quote(schedule, 1)).thenReturn(new OrderPriceSnapshot(
			product, UUID.randomUUID(), schedule, "수업", LocalDateTime.now().plusDays(10), 1,
			new BigDecimal("10000"), new BigDecimal("10000"), new BigDecimal("1000"),
			new BigDecimal("1000"), new BigDecimal("9000"), new BigDecimal("8000")
		));
		when(stockReservations.reserve(any())).thenAnswer(invocation -> {
			Order order = invocation.getArgument(0);
			assertThat(stored.get(order.getId()).getPgAmount()).isNotNull();
			return new StockReservationSnapshot(order.getId(), "RESERVED", UUID.randomUUID(), schedule, 1);
		});
		doAnswer(i -> ((Order)i.getArgument(0)).getId()).when(depositHolds).hold(any());
		when(payments.prepare(
			any(),
			any(),
			any(),
			any()
		))
			.thenAnswer(
				i ->
					new PaymentPrepareResponseDto(
						payment,
						i.getArgument(0),
						i.getArgument(1),
						((BigDecimal)i.getArgument(1)).signum() == 0
							? "PAID"
							: "READY",
						LocalDateTime.now()
					));
	}

	CreateOrderRequestDto request(String key, String deposit) {
		BigDecimal depositAmount = new BigDecimal(deposit);
		return request(key, depositAmount, new BigDecimal("8000").subtract(depositAmount));
	}

	CreateOrderRequestDto request(String key, BigDecimal deposit, BigDecimal expectedPgAmount) {
		return new CreateOrderRequestDto(
			product,
			schedule,
			1,
			new BigDecimal("10000"),
			deposit,
			expectedPgAmount,
			null,
			"TOSS",
			key
		);
	}

	@Test
	void changedCheckoutAmountTerminatesWithoutPreparingPayment() {
		CreateOrderRequestDto request = request("stale", new BigDecimal("2000"), new BigDecimal("5000"));
		CreateOrderResponseDto response = service.create(user, request);

		assertThat(response.status()).isEqualTo(OrderStatus.FAILED);
		assertThat(response.nextAction()).isEqualTo("FINISHED");
		assertThat(response.checkoutRejectionCode()).isEqualTo("ORDER_CHECKOUT_AMOUNT_CHANGED");
		verifyNoInteractions(depositHolds, payments);
		verifyNoInteractions(outbox);

		CreateOrderResponseDto retried = service.create(user, request);
		assertThat(retried.id()).isEqualTo(response.id());
		assertThat(retried.checkoutRejectionCode()).isEqualTo(response.checkoutRejectionCode());
		verifyNoInteractions(stockReservations);
		OrderController controller = new OrderController(service, mock(CheckoutQuoteService.class));
		assertThat(controller.create(user, request).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
	}

	@Test
	void quoteShowsTheServerAmountWithoutStartingAnOrder() {
		DepositBalancePort balances = mock(DepositBalancePort.class);
		when(balances.getBalance(user)).thenReturn(new BigDecimal("3000"));
		CheckoutQuoteService checkout = new CheckoutQuoteService(productPrices, balances);

		CheckoutQuoteResponseDto quote = checkout.quote(
			user, new CheckoutQuoteRequestDto(product, schedule, 1, new BigDecimal("2000.20"), null)
		);

		assertThat(quote.pgAmount()).isEqualByComparingTo("5999");
		assertThat(quote.totalAmount()).isEqualByComparingTo("7999.20");
		assertThat(quote.roundingAdjustmentAmount()).isEqualByComparingTo("0.80");
		assertThat(quote.maxUsableDeposit()).isEqualByComparingTo("3000");
		verifyNoInteractions(stockReservations, depositHolds, payments, outbox);
		assertThat(stored).isEmpty();

		CreateOrderResponseDto order = service.create(user, request("quoted", quote.depositAmount(), quote.pgAmount()));
		assertThat(order.pgAmount()).isEqualByComparingTo(quote.pgAmount());
		assertThat(order.totalAmount()).isEqualByComparingTo(quote.totalAmount());
	}

	@Test
	void unavailableDepositTerminatesAndReleasesReservedStock() {
		doThrow(new OrderResourceRejectedException(OrderErrorCode.ORDER_DEPOSIT_NOT_AVAILABLE))
			.when(depositHolds).hold(any());

		CreateOrderResponseDto response = service.create(user, request("deposit-unavailable", "2000"));

		assertThat(response.status()).isEqualTo(OrderStatus.FAILED);
		assertThat(response.checkoutRejectionCode()).isEqualTo("ORDER_DEPOSIT_NOT_AVAILABLE");
		verifyNoInteractions(payments);
		verify(outbox).save(argThat(event -> event.getEventType() == EventType.ORDER_STOCK_RELEASE_REQUESTED));
	}

	@Test
	void createsOrderBeforeSideEffectsAndSendsOnlyPgAmount() {
		CreateOrderResponseDto response = service.create(user, request("key", "2000"));
		assertThat(response.pgAmount()).isEqualByComparingTo("6000");
		assertThat(response.paymentId()).isEqualTo(payment);
		assertThat(response.status()).isEqualTo(OrderStatus.PENDING);
		verify(payments)
			.prepare(
				eq(response.id()),
				eq(new BigDecimal("6000.00")),
				eq("TOSS"),
				any()
			);
		assertThat(stored.get(response.id()).getSellerGrossAmount()).isEqualByComparingTo("9000");
		verify(orders, times(2)).findByIdForUpdate(response.id());
		verify(orders, never()).findById(response.id());
	}

	@Test
	void sameRequestKeyDoesNotReserveOrHoldTwice() {
		CreateOrderResponseDto first = service.create(user, request("key", "2000"));
		when(payments.get(first.id()))
			.thenReturn(
				new PaymentPrepareResponseDto(
					payment,
					first.id(),
					first.pgAmount(),
					"READY"
				));
		CreateOrderResponseDto second = service.create(user, request("key", "2000"));
		assertThat(second.id()).isEqualTo(first.id());
		verify(stockReservations, times(1)).reserve(any());
		verify(depositHolds, times(1)).hold(any());
		assertThatThrownBy(() -> service.create(user, request("key", "3000")))
			.isInstanceOfSatisfying(BusinessException.class,
				error -> assertThat(error.getErrorCode()).isEqualTo(
					OrderErrorCode.ORDER_REQUEST_KEY_CONFLICT));
		assertThatThrownBy(() -> service.create(user, request("key", new BigDecimal("2000"), new BigDecimal("5000"))))
			.isInstanceOfSatisfying(BusinessException.class,
				error -> assertThat(error.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_REQUEST_KEY_CONFLICT));
	}

	@Test
	void fullDepositCompletesImmediatelyAndPublishesParticipantEvents() {
		CreateOrderResponseDto response = service.create(user, request("key", "8000"));
		Order o = stored.get(response.id());
		assertThat(response.requiresPgPayment()).isFalse();
		assertThat(response.nextAction()).isEqualTo("COMPLETED");
		assertThat(o.getStatus()).isEqualTo(OrderStatus.PAID);
		verify(outbox).save(argThat(e -> e.getEventType() == EventType.SETTLEMENT_PAYMENT_COMPLETED));
		verify(outbox).save(argThat(e -> e.getEventType() == EventType.ORDER_COMPLETED));
		verify(outbox).save(argThat(e -> e.getEventType() == EventType.ORDER_STOCK_CONFIRM_REQUESTED
			&& e.getEventType().getTopic().equals("order.events")));
		verify(outbox).save(argThat(e -> e.getEventType() == EventType.ORDER_DEPOSIT_CAPTURE_REQUESTED));
		assertThat(cancellationService.beginCancellation(o.getId(), user)).isNotNull();
		clearInvocations(stockReservations, depositHolds, payments);
		workflow.advance(o.getId());
		verifyNoInteractions(stockReservations, depositHolds, payments);
	}

	@Test
	void lostHoldResponseIsRetriedWithSameOrder() {
		doThrow(new org.springframework.web.client.ResourceAccessException("timeout"))
			.when(depositHolds)
			.hold(any());
		CreateOrderResponseDto first = service.create(user, request("key", "2000"));
		assertThat(first.status()).isEqualTo(OrderStatus.PENDING);
		assertThat(first.nextAction()).isEqualTo("WAIT_FOR_ORDER");
		doAnswer(i -> ((Order)i.getArgument(0)).getId()).when(depositHolds).hold(any());
		CreateOrderResponseDto second = service.create(user, request("key", "2000"));
		assertThat(second.id()).isEqualTo(first.id());
		assertThat(second.paymentId()).isEqualTo(payment);
		verify(stockReservations, times(2)).reserve(argThat(order -> order.getId().equals(first.id())));
		verify(depositHolds, times(2)).hold(argThat(order -> order.getId().equals(first.id())));
		verify(productPrices, times(1)).quote(schedule, 1);
	}

	@Test
	void lostPaymentPreparationResponseReusesTheSameOrderAndPrice() {
		doThrow(new org.springframework.web.client.ResourceAccessException("response lost"))
			.doAnswer(invocation -> new PaymentPrepareResponseDto(
				payment, invocation.getArgument(0), invocation.getArgument(1), "READY"
			))
			.when(payments).prepare(any(), any(), any(), any());

		CreateOrderRequestDto request = request("lost-payment-response", "2000");
		CreateOrderResponseDto first = service.create(user, request);
		assertThat(first.status()).isEqualTo(OrderStatus.PENDING);
		assertThat(first.paymentId()).isNull();

		CreateOrderResponseDto resumed = service.create(user, request);

		assertThat(resumed.id()).isEqualTo(first.id());
		assertThat(resumed.paymentId()).isEqualTo(payment);
		assertThat(resumed.nextAction()).isEqualTo("PG_REQUIRED");
		verify(payments, times(2)).prepare(
			eq(first.id()), eq(first.pgAmount()), eq("TOSS"), eq(first.paymentDeadline())
		);
		verify(productPrices).quote(schedule, 1);
	}

	@Test
	void expiryDoesNotReleaseWhilePgResultIsUnknown() {
		CreateOrderResponseDto response = service.create(user, request("key", "2000"));
		Order o = stored.get(response.id());
		ReflectionTestUtils.setField(o, "paymentDeadline", Instant.now().minusSeconds(1));
		when(payments.expire(any(), any(), any()))
			.thenReturn(
				new PaymentPrepareResponseDto(
					payment,
					o.getId(),
					o.getPgAmount(),
					"UNKNOWN"
				));
		workflow.advance(o.getId());
		verify(outbox, never()).save(argThat(e -> e.getEventType() == EventType.ORDER_STOCK_RELEASE_REQUESTED));
		verify(outbox, never()).save(argThat(e -> e.getEventType() == EventType.ORDER_DEPOSIT_RELEASE_REQUESTED));
	}

	@Test
	void expiresAndReleasesResourcesWhenPaymentWasNotPrepared() {
		doThrow(new org.springframework.web.client.ResourceAccessException("connection unavailable"))
			.when(payments).prepare(any(), any(), any(), any());
		CreateOrderResponseDto response = service.create(user, request("expired-before-payment", "2000"));
		Order order = stored.get(response.id());
		assertThat(order.getPaymentId()).isNull();
		ReflectionTestUtils.setField(order, "paymentDeadline", Instant.now().minusSeconds(1));
		when(payments.expire(any(), any(), any())).thenReturn(
			new PaymentPrepareResponseDto(payment, order.getId(), order.getPgAmount(), "EXPIRED")
		);

		workflow.advance(order.getId());

		assertThat(order.getStatus()).isEqualTo(OrderStatus.EXPIRED);
		verify(outbox).save(argThat(event -> event.getEventType() == EventType.ORDER_STOCK_RELEASE_REQUESTED));
		verify(outbox).save(argThat(event -> event.getEventType() == EventType.ORDER_DEPOSIT_RELEASE_REQUESTED));
	}

	@Test
	void cancellationUsesSellerGrossAndExistingPolicyAfterCompletion() {
		CreateOrderResponseDto response = service.create(user, request("key", "8000"));
		Order o = stored.get(response.id());
		OrderRefund c = cancellationService.beginCancellation(o.getId(), user);
		UUID refund = UUID.randomUUID();
		when(payments.cancel(
			eq(o.getId()),
			eq(payment),
			any(),
			eq(c.getId())
		))
			.thenReturn(
				new InternalRefundResponseDto(
					refund,
					payment,
					BigDecimal.ZERO,
					LocalDateTime.now(),
					"COMPLETED"
				));
		workflow.cancel(o.getId());
		assertThat(c.getStatus()).isEqualTo(OrderRefund.Status.PROCESSING);
		assertThat(o.getStatus()).isEqualTo(OrderStatus.PAID);
		service.completeRefund(new jabaclass.order.application.dto.PaymentRefundCompletedEvent(
			UUID.randomUUID(),
			o.getId(),
			payment,
			refund,
			c.getId(),
			BigDecimal.ZERO,
			LocalDateTime.now()
		));
		assertThat(o.getStatus()).isEqualTo(OrderStatus.PAID);
		assertThat(service.getRefundInfo(user, o.getId()).status()).isEqualTo("COMPLETED");
		assertThat(c.getTotalRefundAmount()).isEqualByComparingTo("8000");
		assertThat(c.getSellerGrossReversalAmount()).isEqualByComparingTo("9000");
		assertThat(c.getStatus()).isEqualTo(OrderRefund.Status.COMPLETED);
		verify(outbox)
			.save(
				argThat(
					e ->
						e.getEventType() == EventType.SETTLEMENT_REFUND_COMPLETED
							&& e.getPayload().contains("9000")));
		workflow.cancel(o.getId());
		verify(payments, times(1)).cancel(
			any(),
			any(),
			any(),
			any()
		);
	}

	@Test
	void unknownPaymentDoesNotAskFrontendToStartAnotherPgCheckout() {
		CreateOrderResponseDto first = service.create(user, request("key", "2000"));
		when(payments.get(first.id()))
			.thenReturn(
				new PaymentPrepareResponseDto(
					payment,
					first.id(),
					first.pgAmount(),
					"UNKNOWN"
				));
		CreateOrderResponseDto retried = service.create(user, request("key", "2000"));
		assertThat(retried.paymentStatus()).isEqualTo("UNKNOWN");
		assertThat(retried.requiresPgPayment()).isFalse();
		assertThat(retried.nextAction()).isEqualTo("WAIT_FOR_ORDER");
	}
}
