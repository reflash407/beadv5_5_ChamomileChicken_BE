package jabaclass.ai.domain.model;

import java.math.BigDecimal;
import java.util.UUID;

public record ProductEmbeddingMetadata(
	UUID productId,
	String title,
	String description,
	BigDecimal price,
	String roadAddress,
	String status,
	Integer popularity
) {
}
