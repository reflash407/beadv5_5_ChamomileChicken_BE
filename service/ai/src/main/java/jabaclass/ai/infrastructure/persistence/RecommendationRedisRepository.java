package jabaclass.ai.infrastructure.persistence;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.ai.domain.repository.RecommendationCacheRepository;
import jabaclass.ai.presentation.dto.response.RecommendationItemDto;
import jabaclass.ai.presentation.dto.response.RecommendationResponseDto;
import jabaclass.ai.presentation.dto.response.RecommendationStatus;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class RecommendationRedisRepository implements RecommendationCacheRepository {

	private static final String KEY_FORMAT = "user:%s:recommendation:v2";
	private static final Duration TTL = Duration.ofMinutes(20);
	private static final int DELETE_BATCH_SIZE = 100;

	private static final RedisScript<String> START_GENERATION = RedisScript.of("""
		local current = redis.call('GET', KEYS[1])
		if current then
			return current
		end
		redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2])
		return nil
		""", String.class);

	private static final RedisScript<Long> FINISH_GENERATION = RedisScript.of("""
		local current = redis.call('GET', KEYS[1])
		if current and cjson.decode(current).generationId == ARGV[1] then
			redis.call('SET', KEYS[1], ARGV[2], 'PX', ARGV[3])
			return 1
		end
		return 0
		""", Long.class);

	private final StringRedisTemplate redisTemplate;
	private final ObjectMapper objectMapper;

	@Override
	public RecommendationResponseDto get(UUID userId) {
		String value = redisTemplate.opsForValue().get(KEY_FORMAT.formatted(userId));
		return readResponse(value);
	}

	@Override
	public RecommendationResponseDto startGeneration(UUID userId, UUID generationId, RecommendationResponseDto pending) {
		CachedRecommendation entry = new CachedRecommendation(pending.status(), pending.recommendations(), generationId);
		String existing = redisTemplate.execute(
			START_GENERATION,
			List.of(KEY_FORMAT.formatted(userId)),
			writeValue(entry),
			Long.toString(TTL.toMillis())
		);

		return readResponse(existing);
	}

	@Override
	public void finishGeneration(UUID userId, UUID generationId, RecommendationResponseDto result) {
		redisTemplate.execute(
			FINISH_GENERATION,
			List.of(KEY_FORMAT.formatted(userId)),
			generationId.toString(),
			writeValue(result),
			Long.toString(TTL.toMillis())
		);
	}

	@Override
	public void delete(UUID userId) {
		redisTemplate.delete(KEY_FORMAT.formatted(userId));
	}

	@Override
	public void deleteAll() {
		ScanOptions options = ScanOptions.scanOptions()
			.match(KEY_FORMAT.formatted("*"))
			.count(DELETE_BATCH_SIZE)
			.build();

		try (Cursor<String> cursor = redisTemplate.scan(options)) {
			List<String> batch = new ArrayList<>(DELETE_BATCH_SIZE);
			while (cursor.hasNext()) {
				batch.add(cursor.next());
				if (batch.size() >= DELETE_BATCH_SIZE) {
					redisTemplate.delete(batch);
					batch.clear();
				}
			}

			if (!batch.isEmpty()) {
				redisTemplate.delete(batch);
			}
		}
	}

	private RecommendationResponseDto readResponse(String value) {
		if (value == null) {
			return null;
		}

		try {
			CachedRecommendation entry = objectMapper.readValue(value, CachedRecommendation.class);
			return new RecommendationResponseDto(entry.status(), entry.recommendations());
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("추천 캐시 역직렬화 실패", e);
		}
	}

	private String writeValue(Object value) {
		try {
			return objectMapper.writeValueAsString(value);
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("추천 캐시 직렬화 실패", e);
		}
	}

	private record CachedRecommendation(
		RecommendationStatus status,
		List<RecommendationItemDto> recommendations,
		UUID generationId
	) {
	}
}
