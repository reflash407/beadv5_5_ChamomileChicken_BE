package jabaclass.ai.application.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jabaclass.ai.application.dto.CandidateClassDto;
import jabaclass.ai.application.port.external.RecommendationReasonPort;
import jabaclass.ai.domain.repository.RecommendationCacheRepository;
import jabaclass.ai.presentation.dto.response.RecommendationItemDto;
import jabaclass.ai.presentation.dto.response.RecommendationResponseDto;
import jabaclass.ai.presentation.dto.response.RecommendationStatus;
import lombok.extern.slf4j.Slf4j;

/**
 * 추천 이유를 비동기로 만드는 서비스
 */
@Service
@Slf4j
public class RecommendationReasonAsyncService {

	private final RecommendationReasonPort recommendationReasonPort;
	private final RecommendationCacheRepository recommendationCacheRepository;
	private final Counter recommendationReasonSuccessCounter;
	private final Counter recommendationReasonFailureCounter;
	private final Timer recommendationReasonLatencyTimer;

	public RecommendationReasonAsyncService(
		RecommendationReasonPort recommendationReasonPort,
		RecommendationCacheRepository recommendationCacheRepository,
		MeterRegistry meterRegistry
	) {
		this.recommendationReasonPort = recommendationReasonPort;
		this.recommendationCacheRepository = recommendationCacheRepository;
		this.recommendationReasonSuccessCounter = meterRegistry.counter("ai.recommendation.reason.success");
		this.recommendationReasonFailureCounter = meterRegistry.counter("ai.recommendation.reason.failure");
		this.recommendationReasonLatencyTimer = meterRegistry.timer("ai.recommendation.reason.latency");
	}

	@Async("recommendationReasonExecutor")
	public void generateAndCache(
		UUID userId,
		UUID generationId,
		List<CandidateClassDto> candidates,
		RecommendationResponseDto pendingResponse
	) {
		Timer.Sample sample = Timer.start();
		try {
			RecommendationResponseDto result = generateResult(userId, candidates, pendingResponse.recommendations());
			recommendationCacheRepository.finishGeneration(userId, generationId, result);
		} catch (RuntimeException e) {
			log.error("추천 이유 결과를 Redis에 저장하지 못했습니다. userId={}, generationId={}", userId, generationId, e);
		} finally {
			sample.stop(recommendationReasonLatencyTimer);
		}
	}

	private RecommendationResponseDto generateResult(
		UUID userId,
		List<CandidateClassDto> candidates,
		List<RecommendationItemDto> pendingItems
	) {
		try {
			Map<UUID, String> reasons = recommendationReasonPort.generateRecommendationReasons(candidates);
			List<RecommendationItemDto> items = pendingItems.stream()
				.map(item -> new RecommendationItemDto(
					item.productId(),
					item.title(),
					reasons.getOrDefault(item.productId(), item.reason())
				))
				.toList();

			recommendationReasonSuccessCounter.increment();
			return new RecommendationResponseDto(RecommendationStatus.COMPLETED, items);
		} catch (RuntimeException e) {
			log.warn("추천 이유 생성 실패. userId={}", userId, e);
			recommendationReasonFailureCounter.increment();
			return new RecommendationResponseDto(RecommendationStatus.FAILED, pendingItems);
		}
	}
}
