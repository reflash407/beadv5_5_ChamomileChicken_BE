package jabaclass.ai.infrastructure.kafka;

import java.math.BigDecimal;
import java.util.UUID;

import jabaclass.ai.domain.model.ProductEmbeddingMetadata;

public record ProductAiSyncedEvent(
	UUID eventId,
	UUID productId,
	String title,
	String description,
	BigDecimal price,
	String roadAddress,
	String status,
	Integer popularity
) {
	public ProductEmbeddingMetadata toEmbeddingMetadata() {
		return new ProductEmbeddingMetadata(productId, title, description, price, roadAddress, status, popularity);
	}
}
