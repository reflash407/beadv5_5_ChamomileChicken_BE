package jabaclass.order.infrastructure.idempotency;

import java.util.UUID;

import org.springframework.stereotype.Component;

import jabaclass.order.application.port.external.OrderEventReceiptPort;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class OrderEventReceiptAdapter implements OrderEventReceiptPort {

	private final ProcessedEventRepository processedEventRepository;

	@Override
	public boolean isProcessed(UUID eventId) {
		return eventId != null && processedEventRepository.existsById(eventId);
	}

	@Override
	public void markProcessed(UUID eventId) {
		if (eventId != null) {
			processedEventRepository.save(ProcessedEvent.of(eventId));
		}
	}
}
