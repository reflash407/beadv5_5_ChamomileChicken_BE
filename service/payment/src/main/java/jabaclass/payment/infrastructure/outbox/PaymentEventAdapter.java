package jabaclass.payment.infrastructure.outbox;

import java.util.UUID;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.payment.application.port.external.PaymentEventPort;
import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentCancellation;
import jabaclass.payment.infrastructure.kafka.PaymentCompletedEvent;
import jabaclass.payment.infrastructure.kafka.PaymentExpiredEvent;
import jabaclass.payment.infrastructure.kafka.PaymentFailedEvent;
import jabaclass.payment.infrastructure.kafka.PaymentRefundCompletedEvent;
import lombok.RequiredArgsConstructor;

/** 결제 상태 변경 트랜잭션에 참여하여 전송 DTO 직렬화와 Outbox 저장을 담당한다. */
@Component
@RequiredArgsConstructor
public class PaymentEventAdapter implements PaymentEventPort {

	private final OutboxRepository outboxRepository;
	private final ObjectMapper objectMapper;

	@Override
	public void completed(Payment payment) {
		publish(payment, EventType.PAYMENT_COMPLETED, new PaymentCompletedEvent(
			UUID.randomUUID(),
			payment.getId(),
			payment.getOrderId(),
			payment.getPaidAt(),
			payment.getPgAmount()
		));
	}

	@Override
	public void failed(Payment payment) {
		publish(payment, EventType.PAYMENT_FAILED,
			new PaymentFailedEvent(UUID.randomUUID(), payment.getId(), payment.getOrderId()));
	}

	@Override
	public void expired(Payment payment) {
		publish(payment, EventType.PAYMENT_EXPIRED,
			new PaymentExpiredEvent(UUID.randomUUID(), payment.getId(), payment.getOrderId()));
	}

	@Override
	public void refunded(Payment payment, PaymentCancellation refund) {
		publish(payment, EventType.PAYMENT_REFUND_COMPLETED, new PaymentRefundCompletedEvent(
			UUID.randomUUID(),
			refund.getOrderId(),
			payment.getId(),
			refund.getId(),
			refund.getOrderRefundId(),
			refund.getPgRefundAmount(),
			refund.getProcessedAt()
		));
	}

	private void publish(Payment payment, EventType type, Object payload) {
		try {
			outboxRepository.save(OutboxEvent.create(
				"PAYMENT",
				payment.getId().toString(),
				type,
				objectMapper.writeValueAsString(payload)
			));
		} catch (JsonProcessingException exception) {
			throw new IllegalStateException("결제 이벤트 직렬화 실패", exception);
		}
	}
}
