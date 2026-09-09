package jabaclass.ai.application.service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import jabaclass.ai.application.exception.AiProviderException;
import jabaclass.ai.application.port.external.ProductEmbeddingPort;
import jabaclass.ai.application.port.persistence.RecommendationCacheRepository;
import jabaclass.ai.domain.model.ProductEmbedding;
import jabaclass.ai.domain.model.ProductEmbeddingMetadata;
import jabaclass.ai.domain.repository.ProductEmbeddingRepository;
import jabaclass.ai.domain.repository.UserVectorCacheRepository;
import lombok.RequiredArgsConstructor;

/**
 * 상품 정보를 OpenAI 임베딩으로 바꿔 product_embeddings에 저장/갱신하는 서비스
 */
@Service
@RequiredArgsConstructor
public class ProductEmbeddingSyncService {

	private final ProductEmbeddingPort productEmbeddingPort;
	private final ProductEmbeddingRepository productEmbeddingRepository;
	private final UserVectorCacheRepository userVectorCacheRepository;
	private final RecommendationCacheRepository recommendationCacheRepository;

	@Transactional
	public void saveOrUpdate(ProductEmbeddingMetadata product) {
		float[] embedding = productEmbeddingPort.embed(buildEmbeddingText(product));
		validateEmbedding(embedding);

		productEmbeddingRepository.upsert(product, embedding);
		invalidateRecommendationCachesAfterCommit();
	}

	@Transactional
	public void delete(UUID productId) {
		productEmbeddingRepository.deleteByProductId(productId);
		invalidateRecommendationCachesAfterCommit();
	}

	private String buildEmbeddingText(ProductEmbeddingMetadata product) {
		List<String> parts = new ArrayList<>();
		if (product.title() != null && !product.title().isBlank()) {
			parts.add("상품명: " + product.title());
		}

		if (product.description() != null && !product.description().isBlank()) {
			parts.add("설명: " + product.description());
		}

		if (product.roadAddress() != null && !product.roadAddress().isBlank()) {
			parts.add("주소: " + product.roadAddress());
		}

		if (parts.isEmpty()) {
			throw new IllegalArgumentException("임베딩할 상품 텍스트가 없습니다.");
		}

		return String.join("\n", parts);
	}

	private void validateEmbedding(float[] embedding) {
		if (embedding == null || embedding.length != ProductEmbedding.DIMENSIONS) {
			throw new AiProviderException("상품 임베딩은 " + ProductEmbedding.DIMENSIONS + "차원이어야 합니다.");
		}

		for (float value : embedding) {
			if (!Float.isFinite(value)) {
				throw new AiProviderException("상품 임베딩에 유효하지 않은 숫자가 포함되어 있습니다.");
			}
		}
	}

	private void invalidateRecommendationCachesAfterCommit() {
		Runnable invalidateTask = () -> {
			userVectorCacheRepository.deleteAllProfiles();
			recommendationCacheRepository.deleteAll();
		};

		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			invalidateTask.run();
			return;
		}

		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				invalidateTask.run();
			}
		});
	}
}
