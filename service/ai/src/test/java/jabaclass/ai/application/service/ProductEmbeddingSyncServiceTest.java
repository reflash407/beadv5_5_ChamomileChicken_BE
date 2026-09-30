package jabaclass.ai.application.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import jabaclass.ai.application.exception.AiProviderException;
import jabaclass.ai.application.port.external.ProductEmbeddingPort;
import jabaclass.ai.application.port.persistence.RecommendationCacheRepository;
import jabaclass.ai.domain.model.ProductEmbedding;
import jabaclass.ai.domain.model.ProductEmbeddingMetadata;
import jabaclass.ai.domain.repository.ProductEmbeddingRepository;
import jabaclass.ai.domain.repository.UserVectorCacheRepository;

@ExtendWith(MockitoExtension.class)
class ProductEmbeddingSyncServiceTest {

	@InjectMocks
	private ProductEmbeddingSyncService productEmbeddingSyncService;

	@Mock
	private ProductEmbeddingPort productEmbeddingPort;

	@Mock
	private ProductEmbeddingRepository productEmbeddingRepository;

	@Mock
	private UserVectorCacheRepository userVectorCacheRepository;

	@Mock
	private RecommendationCacheRepository recommendationCacheRepository;

	@Test
	void 상품_동기화시_임베딩을_생성하고_profile과_snapshot캐시를_무효화한다() {
		ProductEmbeddingMetadata product = product();
		float[] embedding = new float[ProductEmbedding.DIMENSIONS];
		embedding[0] = 0.1f;
		given(productEmbeddingPort.embed("상품명: 가죽 공예 클래스\n설명: 지갑 만들기\n주소: 서울 을지로"))
			.willReturn(embedding);

		productEmbeddingSyncService.saveOrUpdate(product);

		then(productEmbeddingRepository).should().upsert(product, embedding);
		then(userVectorCacheRepository).should().deleteAllProfiles();
		then(recommendationCacheRepository).should().deleteAll();
	}

	@Test
	void 차원이_다른_임베딩은_저장하지_않는다() {
		given(productEmbeddingPort.embed("상품명: 가죽 공예 클래스\n설명: 지갑 만들기\n주소: 서울 을지로"))
			.willReturn(new float[] { 0.1f, 0.2f });

		assertThatThrownBy(() -> productEmbeddingSyncService.saveOrUpdate(product()))
			.isInstanceOf(AiProviderException.class);

		then(productEmbeddingRepository).shouldHaveNoInteractions();
		then(userVectorCacheRepository).shouldHaveNoInteractions();
		then(recommendationCacheRepository).shouldHaveNoInteractions();
	}

	@Test
	void 상품_삭제시_profile과_snapshot캐시를_무효화한다() {
		UUID productId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");

		productEmbeddingSyncService.delete(productId);

		then(productEmbeddingRepository).should().deleteByProductId(productId);
		then(userVectorCacheRepository).should().deleteAllProfiles();
		then(recommendationCacheRepository).should().deleteAll();
		then(productEmbeddingPort).shouldHaveNoInteractions();
	}

	private ProductEmbeddingMetadata product() {
		return new ProductEmbeddingMetadata(
			UUID.fromString("66666666-7777-8888-9999-000000000000"),
			"가죽 공예 클래스",
			"지갑 만들기",
			new BigDecimal("89000"),
			"서울 을지로",
			"ENABLE",
			12
		);
	}
}
