package jabaclass.ai.infrastructure.external.openai;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Component;

import jabaclass.ai.application.exception.AiProviderException;
import jabaclass.ai.application.port.external.ProductEmbeddingPort;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class OpenAiEmbeddingAdapter implements ProductEmbeddingPort {

	private final EmbeddingModel embeddingModel;

	@Override
	public float[] embed(String text) {
		try {
			return embeddingModel.embed(text);
		} catch (RuntimeException e) {
			throw new AiProviderException("OpenAI 상품 임베딩 호출 실패", e);
		}
	}
}
