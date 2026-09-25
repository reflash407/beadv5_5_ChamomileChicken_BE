package jabaclass.ai.application.usecase;

import java.util.UUID;

import jabaclass.ai.application.dto.RecommendationResponseDto;

public interface RecommendationUseCase {

	RecommendationResponseDto recommend(UUID userId);
}
