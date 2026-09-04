package jabaclass.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import jabaclass.ai.application.dto.CandidateClassDto;
import jabaclass.ai.application.port.external.ProductEmbeddingPort;
import jabaclass.ai.application.service.RecommendationReasonAsyncService;
import jabaclass.ai.domain.model.ProductEmbedding;
import jabaclass.ai.domain.repository.RecommendationCacheRepository;
import jabaclass.ai.presentation.dto.response.RecommendationItemDto;
import jabaclass.ai.presentation.dto.response.RecommendationResponseDto;
import jabaclass.ai.presentation.dto.response.RecommendationStatus;

@SpringBootTest
@ActiveProfiles("test")
class AiApplicationTests {

	private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
	private static final HttpServer OPENAI = startServer();
	private static final AtomicReference<JsonNode> EMBEDDING_REQUEST = new AtomicReference<>();
	private static final AtomicReference<JsonNode> CHAT_REQUEST = new AtomicReference<>();
	private static final AtomicReference<String> CHAT_CONTENT = new AtomicReference<>();

	private static final CandidateClassDto POTTERY = candidate("도예 클래스");
	private static final CandidateClassDto PHOTOGRAPHY = candidate("사진 클래스");
	private static final String DEFAULT_REASON = "사용자 취향과 유사한 클래스입니다.";

	@Autowired
	private ProductEmbeddingPort productEmbeddingPort;

	@Autowired
	private RecommendationReasonAsyncService recommendationReasonAsyncService;

	@MockitoBean
	private RecommendationCacheRepository recommendationCacheRepository;

	@DynamicPropertySource
	static void openAiProperties(DynamicPropertyRegistry registry) {
		registry.add("spring.ai.openai.base-url", () -> "http://127.0.0.1:" + OPENAI.getAddress().getPort() + "/v1");
	}

	@AfterAll
	static void stopServer() {
		OPENAI.stop(0);
	}

	@Test
	void 상품_임베딩은_기존_모델과_차원으로_요청한다() {
		String input = "상품명: 도예 클래스";
		float[] embedding = productEmbeddingPort.embed(input);

		assertThat(embedding).hasSize(ProductEmbedding.DIMENSIONS).containsOnly(0.1f);
		JsonNode request = EMBEDDING_REQUEST.get();
		assertThat(request.path("model").asText()).isEqualTo("text-embedding-3-small");
		assertThat(request.path("dimensions").asInt()).isEqualTo(ProductEmbedding.DIMENSIONS);
		assertThat(request.path("input").path(0).asText()).isEqualTo(input);
	}

	@Test
	void 구조화된_응답은_후보_순서를_유지하고_누락된_이유에_기본값을_쓴다() {
		String reason = "카메라 구도와 조명 활용을 실습하는 사진 수업을 추천합니다.";
		CHAT_CONTENT.set("""
			{"reasons":[{"productId":"%s","reason":"%s"},{"productId":"%s","reason":"추가된 상품"}]}
			""".formatted(PHOTOGRAPHY.productId(), reason, UUID.randomUUID()));

		UUID userId = UUID.randomUUID();
		UUID generationId = UUID.randomUUID();

		recommendationReasonAsyncService.generateAndCache(
			userId,
			generationId,
			List.of(POTTERY, PHOTOGRAPHY),
			pendingResponse()
		);

		verify(recommendationCacheRepository, timeout(10_000)).finishGeneration(
			userId,
			generationId,
			new RecommendationResponseDto(
				RecommendationStatus.COMPLETED,
				List.of(item(POTTERY, DEFAULT_REASON), item(PHOTOGRAPHY, reason))
			)
		);
		JsonNode request = CHAT_REQUEST.get();
		assertThat(request.path("model").asText()).isEqualTo("gpt-5.4-mini");
		JsonNode responseFormat = request.path("response_format");
		JsonNode jsonSchema = responseFormat.path("json_schema");
		assertThat(responseFormat.path("type").asText()).isEqualTo("json_schema");
		assertThat(jsonSchema.path("strict").asBoolean()).isTrue();
		JsonNode schema = jsonSchema.path("schema");
		assertThat(schema.path("required").toString()).isEqualTo("[\"reasons\"]");
		assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
		assertThat(request.path("messages").toString()).contains(POTTERY.productId().toString(), "사진 클래스");
	}

	@Test
	void 해석할_수_없는_모델_응답은_기본_이유와_FAILED로_저장한다() {
		CHAT_CONTENT.set("잘못된 응답");
		UUID userId = UUID.randomUUID();
		UUID generationId = UUID.randomUUID();
		RecommendationResponseDto pending = pendingResponse();

		recommendationReasonAsyncService.generateAndCache(userId, generationId, List.of(POTTERY, PHOTOGRAPHY), pending);

		verify(recommendationCacheRepository, timeout(10_000)).finishGeneration(
			userId,
			generationId,
			new RecommendationResponseDto(RecommendationStatus.FAILED, pending.recommendations())
		);
	}

	private static HttpServer startServer() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/v1/embeddings", exchange -> {
				String values = String.join(",", Collections.nCopies(ProductEmbedding.DIMENSIONS, "0.1"));
				String body = """
					{"object":"list","model":"text-embedding-3-small",
					"data":[{"object":"embedding","index":0,"embedding":[%s]}],
					"usage":{"prompt_tokens":5,"total_tokens":5}}
					""".formatted(values);
				respond(exchange, EMBEDDING_REQUEST, body);
			});
			server.createContext("/v1/chat/completions", exchange -> {
				String body = """
					{"id":"chat-test","object":"chat.completion","created":0,"model":"gpt-5.4-mini",
					"choices":[{"index":0,"message":{"role":"assistant","content":%s},"finish_reason":"stop"}]}
					""".formatted(OBJECT_MAPPER.writeValueAsString(CHAT_CONTENT.get()));
				respond(exchange, CHAT_REQUEST, body);
			});
			server.start();
			return server;
		} catch (IOException e) {
			throw new IllegalStateException("테스트 OpenAI 서버를 시작하지 못했습니다.", e);
		}
	}

	private static void respond(HttpExchange exchange, AtomicReference<JsonNode> request, String body) throws IOException {
		try (exchange) {
			request.set(OBJECT_MAPPER.readTree(exchange.getRequestBody()));
			byte[] response = body.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, response.length);
			exchange.getResponseBody().write(response);
		}
	}

	private static RecommendationResponseDto pendingResponse() {
		return new RecommendationResponseDto(
			RecommendationStatus.PENDING,
			List.of(item(POTTERY, DEFAULT_REASON), item(PHOTOGRAPHY, DEFAULT_REASON))
		);
	}

	private static CandidateClassDto candidate(String title) {
		return new CandidateClassDto(UUID.randomUUID(), title, "클래스 소개", null, "서울");
	}

	private static RecommendationItemDto item(CandidateClassDto candidate, String reason) {
		return new RecommendationItemDto(candidate.productId(), candidate.title(), reason);
	}

}
