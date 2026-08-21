package jabaclass.order.kafka;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.verifyNoInteractions;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator.ReplaceUnderscores;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.order.common.error.BusinessException;
import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.application.dto.PaymentRefundCompletedEvent;
import jabaclass.order.application.port.external.DepositHoldPort;
import jabaclass.order.application.port.external.StockReservationPort;
import jabaclass.order.application.service.OrderRefundService;
import jabaclass.order.application.service.OrderWorkflowService;
import jabaclass.order.application.service.OrderWorkflowStateService;
import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderRefund;
import jabaclass.order.domain.model.OrderPriceSnapshot;
import jabaclass.order.domain.model.OrderStatus;
import jabaclass.order.domain.repository.OrderRepository;
import jabaclass.order.infrastructure.client.payment.PaymentAdapter;
import jabaclass.order.infrastructure.idempotency.ProcessedEventRepository;
import jabaclass.order.infrastructure.kafka.payment.PaymentEventsConsumer;
import jabaclass.order.infrastructure.outbox.EventType;
import jabaclass.order.infrastructure.outbox.OutboxEvent;
import jabaclass.order.infrastructure.outbox.OutboxRepository;

/** 실제 Kafka 수신 후 주문 상태와 참가 서비스용 Outbox가 함께 커밋되는지 검증한다. */
@SpringBootTest
@ActiveProfiles("test")
@EmbeddedKafka(
	partitions = 3,
	topics = {"payment.events", "payment.events.dlq"})
@DirtiesContext
@DisplayNameGeneration(ReplaceUnderscores.class)
@SuppressWarnings("NonAsciiCharacters")
class PaymentEventsConsumerTest {
	@Autowired
	private KafkaTemplate<String, String> kafkaTemplate;
	@Autowired
	private OrderRepository orderRepository;
	@Autowired
	private OutboxRepository outboxRepository;
	@Autowired
	private ProcessedEventRepository processedEventRepository;
	@Autowired
	private ObjectMapper objectMapper;
	@Autowired
	private OrderWorkflowService workflow;
	@Autowired
	private OrderWorkflowStateService state;
	@Autowired
	private PaymentEventsConsumer consumer;
	@MockitoBean
	private StockReservationPort stockReservations;
	@MockitoBean
	private DepositHoldPort depositHolds;
	@Autowired
	private OrderRefundService cancellationService;
	@MockitoBean
	private PaymentAdapter payments;

	@Test
	void PAYMENT_COMPLETED는_참가서비스_응답없이_PAID와_후속이벤트를_함께_저장한다() throws Exception {
		Order order = savedPendingOrder();
		UUID eventId = UUID.randomUUID();
		send("PAYMENT_COMPLETED", completed(eventId, order));
		awaitProcessed(eventId);
		Order updated = orderRepository.findById(order.getId()).orElseThrow();
		assertThat(updated.getStatus()).isEqualTo(OrderStatus.PAID);
		assertThat(updated.canCancel()).isTrue();
		assertThat(events(order, "SETTLEMENT_PAYMENT_COMPLETED")).isEqualTo(1);
		assertThat(events(order, "ORDER_STOCK_CONFIRM_REQUESTED")).isEqualTo(1);
		assertThat(events(order, "ORDER_DEPOSIT_CAPTURE_REQUESTED")).isEqualTo(1);
		assertThat(events(order, "ORDER_COMPLETED")).isEqualTo(1);
		assertThat(outboxRepository.findAll())
			.filteredOn(e -> e.getAggregateId().equals(order.getId().toString())
				&& e.getEventType().name().startsWith("ORDER_"))
			.allSatisfy(e -> assertThat(e.getEventType().getTopic()).isEqualTo("order.events"));
		workflow.advance(order.getId());
		verifyNoInteractions(stockReservations, depositHolds);
	}

	@Test
	void PAYMENT_FAILED는_실패상태와_해제이벤트를_함께_저장한다() throws Exception {
		assertTerminated("PAYMENT_FAILED", OrderStatus.FAILED);
	}

	@Test
	void PAYMENT_EXPIRED는_만료상태와_해제이벤트를_함께_저장한다() throws Exception {
		assertTerminated("PAYMENT_EXPIRED", OrderStatus.EXPIRED);
	}

	private void assertTerminated(String type, OrderStatus expected) throws Exception {
		Order order = savedPendingOrder();
		UUID eventId = UUID.randomUUID();
		send(type, objectMapper.writeValueAsString(
			new TestFailedEvent(eventId, order.getPaymentId(), order.getId())));
		awaitProcessed(eventId);
		Order updated = orderRepository.findById(order.getId()).orElseThrow();
		assertThat(updated.getStatus()).isEqualTo(expected);
		assertThat(updated.getPaymentStatusSnapshot()).isEqualTo(expected.name());
		assertThat(events(order, "ORDER_STOCK_RELEASE_REQUESTED")).isEqualTo(1);
		assertThat(events(order, "ORDER_DEPOSIT_RELEASE_REQUESTED")).isEqualTo(1);
		verifyNoInteractions(stockReservations, depositHolds);
	}

	@Test
	void 동일_결제이벤트의_재전달은_매출과_참가서비스_이벤트를_중복생성하지_않는다() throws Exception {
		Order order = savedPendingOrder();
		UUID eventId = UUID.randomUUID();
		String payload = completed(eventId, order);
		send("PAYMENT_COMPLETED", payload);
		awaitProcessed(eventId);
		consumeAgain("PAYMENT_COMPLETED", payload);
		assertThat(events(order, "SETTLEMENT_PAYMENT_COMPLETED")).isEqualTo(1);
		assertThat(events(order, "ORDER_STOCK_CONFIRM_REQUESTED")).isEqualTo(1);
		assertThat(events(order, "ORDER_DEPOSIT_CAPTURE_REQUESTED")).isEqualTo(1);
		assertThat(events(order, "ORDER_COMPLETED")).isEqualTo(1);
	}

	@Test
	void PG취소완료_이벤트는_주문취소와_재고_포인트_정산이벤트를_함께_저장한다() throws Exception {
		Order order = savedPendingOrder(2);
		UUID paidEvent = UUID.randomUUID();
		send("PAYMENT_COMPLETED", completed(paidEvent, order));
		awaitProcessed(paidEvent);
		OrderRefund cancellation = cancellationService.beginCancellation(order.getId(), order.getUserId());
		UUID refundEvent = UUID.randomUUID();
		String payload = objectMapper.writeValueAsString(new PaymentRefundCompletedEvent(
			refundEvent,
			order.getId(),
			order.getPaymentId(),
			UUID.randomUUID(),
			cancellation.getId(),
			cancellation.getPgRefundAmount(),
			LocalDateTime.now()
		));
		send("PAYMENT_REFUND_COMPLETED", payload);
		awaitProcessed(refundEvent);
		assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus())
			.isEqualTo(OrderStatus.PAID);
		assertThat(cancellationService.cancellation(order.getId()).getStatus())
			.isEqualTo(OrderRefund.Status.COMPLETED);
		assertThat(events(order, "ORDER_STOCK_REFUND_REQUESTED")).isEqualTo(1);
		assertThat(events(order, "ORDER_DEPOSIT_RETURN_REQUESTED")).isEqualTo(1);
		assertThat(events(order, "SETTLEMENT_REFUND_COMPLETED")).isEqualTo(1);
		OutboxEvent settlementEvent = outboxRepository.findAll().stream()
			.filter(e -> e.getAggregateId().equals(order.getId().toString())
				&& e.getEventType() == EventType.SETTLEMENT_REFUND_COMPLETED)
			.findFirst().orElseThrow();
		assertThat(objectMapper.readTree(settlementEvent.getPayload()).get("quantity").asInt()).isEqualTo(2);
		OutboxEvent pointEvent = outboxRepository.findAll().stream()
			.filter(e -> e.getAggregateId().equals(order.getId().toString())
				&& e.getEventType() == EventType.ORDER_DEPOSIT_RETURN_REQUESTED)
			.findFirst().orElseThrow();
		JsonNode json = objectMapper.readTree(pointEvent.getPayload());
		assertThat(json.get("amount").decimalValue()).isEqualByComparingTo(cancellation.getDepositRefundAmount());
		assertThat(json.get("cancellationId").asText()).isEqualTo(cancellation.getId().toString());
		consumeAgain("PAYMENT_REFUND_COMPLETED", payload);
		assertThat(events(order, "ORDER_STOCK_REFUND_REQUESTED")).isEqualTo(1);
		assertThat(events(order, "ORDER_DEPOSIT_RETURN_REQUESTED")).isEqualTo(1);
		assertThat(events(order, "SETTLEMENT_REFUND_COMPLETED")).isEqualTo(1);
		workflow.cancel(order.getId());
		verifyNoInteractions(stockReservations, depositHolds);
	}

	@Test
	void 취소금액이_다르면_주문상태와_후속이벤트는_변경되지_않는다() throws Exception {
		Order order = savedPendingOrder();
		UUID paidEvent = UUID.randomUUID();
		send("PAYMENT_COMPLETED", completed(paidEvent, order));
		awaitProcessed(paidEvent);
		OrderRefund cancellation = cancellationService.beginCancellation(order.getId(), order.getUserId());
		UUID eventId = UUID.randomUUID();
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> cancellationService.refundConfirmed(
				new PaymentRefundCompletedEvent(
					eventId,
					order.getId(),
					order.getPaymentId(),
					UUID.randomUUID(),
					cancellation.getId(),
					cancellation.getPgRefundAmount().add(BigDecimal.ONE),
					LocalDateTime.now()
				)))
			.isInstanceOfSatisfying(BusinessException.class,
				error -> assertThat(error.getErrorCode()).isEqualTo(
					OrderErrorCode.ORDER_PAYMENT_EVENT_INVALID));
		assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.PAID);
		assertThat(cancellationService.cancellation(order.getId()).getStatus()).isEqualTo(
			OrderRefund.Status.PROCESSING);
		assertThat(events(order, "ORDER_STOCK_REFUND_REQUESTED")).isZero();
		assertThat(processedEventRepository.existsById(eventId)).isFalse();
	}

	private void awaitProcessed(UUID id) {
		await().atMost(10, SECONDS).until(() -> processedEventRepository.existsById(id));
	}

	private void consumeAgain(String type, String payload) {
		ConsumerRecord<String, String> record = new org.apache.kafka.clients.consumer.ConsumerRecord<String, String>(
			"payment.events",
			0,
			0,
			null,
			payload
		);
		record.headers().add("eventType", type.getBytes(StandardCharsets.UTF_8));
		consumer.consume(record);
	}

	private long events(Order order, String type) {
		return outboxRepository.findAll().stream()
			.filter(
				e ->
					e.getAggregateId().equals(order.getId().toString())
						&& e.getEventType().name().equals(type))
			.count();
	}

	private Order savedPendingOrder() {
		return savedPendingOrder(1);
	}

	private Order savedPendingOrder(int quantity) {
		UUID product = UUID.randomUUID();
		Order order =
			orderRepository.save(
				Order.pending(
					UUID.randomUUID(),
					product,
					UUID.randomUUID(),
					quantity,
					new BigDecimal("10000"),
					null,
					new BigDecimal("3000"),
					"TOSS",
					UUID.randomUUID().toString(),
					"request",
					Instant.now().plusSeconds(600)
				));
		order.quote(
			new OrderPriceSnapshot(
				product,
				UUID.randomUUID(),
				order.getProductScheduleId(),
				"수업",
				LocalDateTime.now().plusDays(10),
				quantity,
				new BigDecimal("10000"),
				new BigDecimal("10000").multiply(BigDecimal.valueOf(quantity)),
				BigDecimal.ZERO,
				BigDecimal.ZERO,
				new BigDecimal("10000").multiply(BigDecimal.valueOf(quantity)),
				new BigDecimal("10000").multiply(BigDecimal.valueOf(quantity))
			));
		order.attachPayment(UUID.randomUUID());
		return orderRepository.save(order);
	}

	private String completed(UUID eventId, Order order) throws Exception {
		return objectMapper.writeValueAsString(
			new TestEvent(
				eventId,
				order.getPaymentId(),
				order.getId(),
				LocalDateTime.now(java.time.ZoneOffset.UTC),
				order.getPgAmount()
			));
	}

	private void send(String eventType, String payload) throws Exception {
		ProducerRecord<String, String> record = new ProducerRecord<>("payment.events",
			objectMapper.readTree(payload).get("orderId").asText(), payload);
		record.headers().add("eventType", eventType.getBytes(StandardCharsets.UTF_8));
		kafkaTemplate.send(record).get(10, SECONDS);
	}

	record TestEvent(
		UUID eventId,
		UUID paymentId,
		UUID orderId,
		LocalDateTime occurredAt,
		BigDecimal pgAmount) {
	}

	record TestFailedEvent(UUID eventId, UUID paymentId, UUID orderId) {
	}
}
