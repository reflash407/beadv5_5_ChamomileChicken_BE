package jabaclass.settlement.infrastructure.persistence.redis;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.SettlementCalculationForAggregation;
import jabaclass.settlement.domain.repository.SettlementAggregationBuffer;

public final class SettlementRedisLuaHashCalculationAggregator implements SettlementAggregationBuffer {

	private static final Duration KEY_TTL = Duration.ofHours(24);
	private static final byte[] MARKER = bytes("~");
	private static final byte[] ZERO = bytes("0");
	private static final int UUID_BYTES = 2 * Long.BYTES;
	private static final int ARGUMENTS_PER_ROW = 3;
	private static final RedisScript<Long> INCREMENT = RedisScript.of(
		new ClassPathResource("redis/settlement-aggregation-increment-hash.lua"), Long.class);

	private final StringRedisTemplate redis;

	public SettlementRedisLuaHashCalculationAggregator(StringRedisTemplate redis) {
		this.redis = redis;
	}

	@Override
	public void open(String runKey) {
		List<String> keys = keys(runKey);
		redis.execute((RedisCallback<Void>)connection -> {
			connection.multi();
			for (String key : keys) {
				byte[] rawKey = bytes(key);
				connection.hashCommands().hSet(rawKey, MARKER, ZERO);
				connection.keyCommands().expire(rawKey, KEY_TTL);
			}
			List<Object> replies = connection.exec();
			if (replies == null || replies.size() != keys.size() * 2
				|| !replies.stream().allMatch(Boolean.TRUE::equals)) {
				throw mismatch("Redis 정산 합계 Hash 초기화 실패");
			}
			return null;
		});
	}

	@Override
	public void append(String runKey, List<? extends SettlementCalculationForAggregation> batch) {
		byte[][] arguments = new byte[batch.size() * ARGUMENTS_PER_ROW][];
		int index = 0;
		for (SettlementCalculationForAggregation item : batch) {
			UUID id = item.settlementId();
			arguments[index++] = ByteBuffer.allocate(UUID_BYTES)
				.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
			arguments[index++] = bytes(Long.toString(SettlementRedisCalculationAggregator.minorUnits(item.gross())));
			arguments[index++] = bytes(Long.toString(SettlementRedisCalculationAggregator.minorUnits(item.fee())));
		}
		Long processed = redis.execute(INCREMENT, RedisSerializer.byteArray(), null, keys(runKey), (Object[])arguments);
		if (processed == null || processed != batch.size()) {
			throw mismatch("Redis 정산 합계 Hash 누적 건수 불일치");
		}
	}

	@Override
	public PageReader openReader(String runKey, int size) {
		byte[][] keys = keys(runKey).stream().map(SettlementRedisLuaHashCalculationAggregator::bytes)
			.toArray(byte[][]::new);
		RedisConnection connection = redis.getRequiredConnectionFactory().getConnection();
		try {
			Long existing = connection.keyCommands().exists(keys);
			Long countWithMarker = connection.hashCommands().hLen(keys[2]);
			if (existing == null || existing != keys.length || countWithMarker == null || countWithMarker < 1) {
				throw mismatch("Redis 정산 합계 Hash 누락");
			}
			Cursor<Map.Entry<byte[], byte[]>> cursor =
				connection.hashCommands().hScan(keys[2], ScanOptions.scanOptions().count(size).build());
			return new SettlementRedisHashTotalsPageReader(redis, connection, cursor, keys[0], keys[1],
				countWithMarker - 1, size);
		} catch (RuntimeException exception) {
			connection.close();
			throw exception;
		}
	}

	@Override
	public void close(String runKey) {
		redis.unlink(keys(runKey));
	}

	static boolean isMarker(byte[] field) {
		return field.length == 1 && field[0] == MARKER[0];
	}

	static UUID readId(byte[] field) {
		if (field.length != UUID_BYTES) {
			throw mismatch("Redis 정산 ID 길이 불일치");
		}
		ByteBuffer bytes = ByteBuffer.wrap(field);
		return new UUID(bytes.getLong(), bytes.getLong());
	}

	static BusinessException mismatch(String detail) {
		return new BusinessException(SettlementErrorCode.SETTLEMENT_AGGREGATION_MISMATCH, detail);
	}

	private static byte[] bytes(String value) {
		return StringRedisSerializer.UTF_8.serialize(value);
	}

	private static List<String> keys(String runKey) {
		String prefix = "settlement:aggregation:{" + runKey + "}:hash-";
		return List.of(prefix + "gross", prefix + "fee", prefix + "count");
	}
}
