package jabaclass.payment.infrastructure.kafka;

import java.util.UUID;

public record PaymentExpiredEvent(UUID eventId, UUID paymentId, UUID orderId) {
}
