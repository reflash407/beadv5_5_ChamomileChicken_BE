package jabaclass.ai.application.dto;

import java.util.List;

public record RecommendationResponseDto(
	RecommendationStatus status,
	List<RecommendationItemDto> recommendations
) {
}
