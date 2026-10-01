package jabaclass.product.infrastructure.kafka;

import java.util.UUID;

public record UserNameChangedEvent(UUID userId, String newName) {
}
