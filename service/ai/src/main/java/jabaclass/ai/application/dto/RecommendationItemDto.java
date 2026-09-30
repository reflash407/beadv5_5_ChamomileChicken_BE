package jabaclass.ai.application.dto;

import java.util.UUID;

public record RecommendationItemDto(
	UUID productId,
	String title,
	String reason
) {
}
