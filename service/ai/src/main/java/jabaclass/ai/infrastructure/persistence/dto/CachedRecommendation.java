package jabaclass.ai.infrastructure.persistence.dto;

import java.util.List;
import java.util.UUID;

import jabaclass.ai.application.dto.RecommendationItemDto;
import jabaclass.ai.application.dto.RecommendationStatus;

public record CachedRecommendation(
	RecommendationStatus status,
	List<RecommendationItemDto> recommendations,
	UUID generationId
) {
}
