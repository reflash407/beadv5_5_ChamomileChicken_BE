package jabaclass.settlement.infrastructure.kafka;

import org.springframework.stereotype.Component;

import jabaclass.settlement.application.dto.SettlementPaymentSource;
import jabaclass.settlement.application.dto.SettlementRefundSource;
import jabaclass.settlement.application.service.SettlementTargetService;
import jabaclass.settlement.infrastructure.kafka.dto.SettlementPaymentCompletedEvent;
import jabaclass.settlement.infrastructure.kafka.dto.SettlementRefundCompletedEvent;
import lombok.RequiredArgsConstructor;

/** Kafka 전송 계약을 원천 등록 입력으로 변환한다. */
@Component
@RequiredArgsConstructor
public class SettlementTargetEventHandler {

	private final SettlementTargetService settlementTargetService;

	public void handlePaymentCompleted(SettlementPaymentCompletedEvent event) {
		settlementTargetService.registerPayment(new SettlementPaymentSource(
			event.eventId(),
			event.orderId(),
			event.paymentId(),
			event.sellerId(),
			event.productId(),
			event.settlementBaseAmount(),
			event.occurredAt(),
			event.sourceOperationId(),
			event.originalAmount(),
			event.sellerDiscountAmount(),
			event.platformDiscountAmount(),
			event.quantity()
		));
	}

	public void handleRefundCompleted(SettlementRefundCompletedEvent event) {
		settlementTargetService.registerRefund(new SettlementRefundSource(
			event.eventId(),
			event.orderId(),
			event.paymentId(),
			event.refundId(),
			event.sellerId(),
			event.productId(),
			event.settlementBaseAmount(),
			event.occurredAt(),
			event.orderCancellationId(),
			event.sourceOperationId(),
			event.quantity()
		));
	}
}
