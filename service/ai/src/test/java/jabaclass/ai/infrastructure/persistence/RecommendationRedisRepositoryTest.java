package jabaclass.ai.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.ai.presentation.dto.response.RecommendationItemDto;
import jabaclass.ai.presentation.dto.response.RecommendationResponseDto;
import jabaclass.ai.presentation.dto.response.RecommendationStatus;

@Testcontainers(disabledWithoutDocker = true)
class RecommendationRedisRepositoryTest {

	@Container
	private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

	private static LettuceConnectionFactory connectionFactory;
	private static StringRedisTemplate redisTemplate;
	private static RecommendationRedisRepository repository;

	@BeforeAll
	static void connect() {
		connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
		connectionFactory.afterPropertiesSet();

		redisTemplate = new StringRedisTemplate(connectionFactory);
		repository = new RecommendationRedisRepository(redisTemplate, new ObjectMapper());
	}

	@AfterAll
	static void disconnect() {
		connectionFactory.destroy();
	}

	@Test
	void 무효화된_작업은_캐시를_되살리거나_새_작업을_덮어쓰지_않는다() {
		UUID userId = UUID.randomUUID();
		UUID firstGeneration = UUID.randomUUID();
		UUID nextGeneration = UUID.randomUUID();
		List<RecommendationItemDto> items = List.of(
			new RecommendationItemDto(UUID.randomUUID(), "도예 클래스", "사용자 취향과 유사한 클래스입니다.")
		);
		RecommendationResponseDto pending = new RecommendationResponseDto(RecommendationStatus.PENDING, items);
		RecommendationResponseDto completed = new RecommendationResponseDto(RecommendationStatus.COMPLETED, items);

		assertThat(repository.startGeneration(userId, firstGeneration, pending)).isNull();
		assertThat(repository.startGeneration(userId, nextGeneration, pending)).isEqualTo(pending);

		repository.delete(userId);
		repository.finishGeneration(userId, firstGeneration, completed);
		assertThat(repository.get(userId)).isNull();

		assertThat(repository.startGeneration(userId, nextGeneration, pending)).isNull();
		repository.finishGeneration(userId, firstGeneration, completed);
		assertThat(repository.get(userId)).isEqualTo(pending);

		repository.finishGeneration(userId, nextGeneration, completed);
		assertThat(repository.get(userId)).isEqualTo(completed);
	}

	@Test
	void 기존_v2_캐시_응답을_읽는다() {
		UUID userId = UUID.randomUUID();
		redisTemplate.opsForValue().set(
			"user:%s:recommendation:v2".formatted(userId),
			"""
				{"status":"COMPLETED","recommendations":[]}
				"""
		);

		assertThat(repository.get(userId))
			.isEqualTo(new RecommendationResponseDto(RecommendationStatus.COMPLETED, List.of()));
	}
}
