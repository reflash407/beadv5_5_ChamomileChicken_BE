package jabaclass.order.infrastructure.kafka.payment.dto;

import java.util.UUID;

public record PaymentFailedEvent(UUID eventId, UUID paymentId, UUID orderId) {
}
