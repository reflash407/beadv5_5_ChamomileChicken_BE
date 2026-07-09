package jabaclass.settlement.infrastructure.kafka;

import java.nio.charset.StandardCharsets;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.infrastructure.kafka.dto.SellerApprovedEvent;
import jabaclass.settlement.infrastructure.kafka.dto.SettlementPaymentCompletedEvent;
import jabaclass.settlement.infrastructure.kafka.dto.SettlementRefundCompletedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
public class SettlementEventsConsumer {

	private final SettlementTargetEventHandler settlementTargetEventHandler;
	private final SellerPromotionEventHandler sellerPromotionEventHandler;
	private final ObjectMapper objectMapper;

	@KafkaListener(topics = "settlement.events", groupId = "settlement-service",
		autoStartup = "${spring.kafka.listener.auto-startup:true}")
	public void consume(ConsumerRecord<String, String> record) {
		Header eventTypeHeader = record.headers().lastHeader("eventType");
		if (eventTypeHeader == null) {
			log.warn("settlement.events 헤더 누락. key={}, offset={}", record.key(), record.offset());
			return;
		}
		String eventType = new String(eventTypeHeader.value(), StandardCharsets.UTF_8);
		String message = record.value();

		switch (eventType) {
			case "SETTLEMENT_PAYMENT_COMPLETED" ->
				settlementTargetEventHandler.handlePaymentCompleted(readEvent(message, SettlementPaymentCompletedEvent.class));
			case "SETTLEMENT_REFUND_COMPLETED" ->
				settlementTargetEventHandler.handleRefundCompleted(readEvent(message, SettlementRefundCompletedEvent.class));
			case "USER_SELLER_APPROVED" ->
				sellerPromotionEventHandler.handleSellerApproved(readEvent(message, SellerApprovedEvent.class));
			default -> log.warn("알 수 없는 settlement eventType: {}", eventType);
		}
	}

	private <T> T readEvent(String message, Class<T> eventClass) {
		if (message == null || message.isBlank()) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_EVENT_INVALID);
		}
		try {
			T event = objectMapper.readValue(message, eventClass);
			if (event == null) {
				throw new BusinessException(SettlementErrorCode.SETTLEMENT_EVENT_INVALID);
			}
			return event;
		} catch (JsonProcessingException exception) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_EVENT_INVALID, exception);
		}
	}
}
