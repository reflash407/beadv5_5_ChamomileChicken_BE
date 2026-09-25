package jabaclass.ai.domain.repository;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

import jabaclass.ai.domain.model.ProductEmbeddingMetadata;

public interface ProductEmbeddingRepository {

	Map<UUID, float[]> findAllByProductIds(Collection<UUID> productIds);

	void upsert(ProductEmbeddingMetadata product, float[] embedding);

	void deleteByProductId(UUID productId);
}
