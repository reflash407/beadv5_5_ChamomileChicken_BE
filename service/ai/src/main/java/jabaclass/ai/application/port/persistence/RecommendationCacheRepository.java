package jabaclass.ai.application.port.persistence;

import java.util.UUID;

import jabaclass.ai.application.dto.RecommendationResponseDto;

public interface RecommendationCacheRepository {

	RecommendationResponseDto get(UUID userId);

	/**
	 * 이미 캐시된 추천을 반환하며 새 작업을 등록한 경우에는 null을 반환한다.
	 */
	RecommendationResponseDto startGeneration(UUID userId, UUID generationId, RecommendationResponseDto pending);

	/**
	 * 캐시에 남아 있는 작업 ID가 일치할 때만 생성 결과를 저장한다.
	 */
	void finishGeneration(UUID userId, UUID generationId, RecommendationResponseDto result);

	void delete(UUID userId);

	void deleteAll();
}
