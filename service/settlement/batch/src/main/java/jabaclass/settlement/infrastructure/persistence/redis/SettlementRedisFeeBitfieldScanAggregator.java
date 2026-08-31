package jabaclass.settlement.infrastructure.persistence.redis;

import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.NEXT_SLOT;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.UUID_BYTES;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.bytes;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.mismatch;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.parseSlot;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisCalculationAggregator.minorUnits;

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

import jabaclass.settlement.domain.model.SettlementCalculationForAggregation;
import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;
import jabaclass.settlement.domain.repository.SettlementAggregationBuffer;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class SettlementRedisFeeBitfieldScanAggregator implements SettlementAggregationBuffer {

	private static final Duration KEY_TTL = Duration.ofHours(24);
	private static final RedisScript<Long> INCREMENT = RedisScript.of(
		new ClassPathResource("redis/settlement-aggregation-fee-scan.lua"), Long.class);
	private static final RedisScript<byte[]> PAGE = RedisScript.of(
		new ClassPathResource("redis/settlement-aggregation-fee-scan-page.lua"), byte[].class);

	private final StringRedisTemplate redis;
	private final boolean orderBySettlementId;

	public SettlementRedisFeeBitfieldScanAggregator(StringRedisTemplate redis) {
		this(redis, false);
	}

	@Override
	public void open(String runKey) {
		Keys keys = Keys.forRun(runKey);
		byte[] slots = bytes(keys.slots());
		byte[] primary = bytes(keys.primary());
		byte[] overflow = bytes(keys.overflow());
		redis.execute((RedisCallback<Void>) connection -> {
			connection.multi();
			connection.hashCommands().hSet(slots, NEXT_SLOT, bytes(0));
			connection.stringCommands().set(primary, new byte[0]);
			connection.stringCommands().set(overflow, new byte[0]);
			connection.keyCommands().expire(slots, KEY_TTL);
			connection.keyCommands().expire(primary, KEY_TTL);
			connection.keyCommands().expire(overflow, KEY_TTL);
			List<Object> replies = connection.exec();
			if (replies == null || replies.size() != 6
				|| !replies.subList(3, 6).stream().allMatch(Boolean.TRUE::equals)) {
				throw mismatch("Redis 요율별 HSCAN 집계 키 초기화 실패");
			}
			return null;
		});
	}

	@Override
	public void append(String runKey, List<? extends SettlementCalculationForAggregation> rows) {
		Keys keys = Keys.forRun(runKey);
		Object[] arguments = new Object[rows.size() * 4];
		int index = 0;
		for (SettlementCalculationForAggregation row : rows) {
			UUID id = row.settlementId();
			arguments[index++] = ByteBuffer.allocate(UUID_BYTES)
				.putLong(id.getMostSignificantBits())
				.putLong(id.getLeastSignificantBits())
				.array();
			long rate = SettlementFeeLine.rateMicros(row.appliedFeeRate());
			if (rate < Integer.MIN_VALUE || rate > Integer.MAX_VALUE) {
				throw mismatch("Redis 요율별 HSCAN 레코드의 요율 범위를 벗어났습니다.");
			}
			arguments[index++] = bytes(rate);
			arguments[index++] = bytes(minorUnits(row.gross()));
			arguments[index++] = bytes(minorUnits(row.fee()));
		}
		Long processed = redis.execute(INCREMENT, RedisSerializer.byteArray(), null, keys.all(), arguments);
		if (processed == null || processed != rows.size()) {
			throw mismatch("Redis 요율별 HSCAN 집계 건수 불일치");
		}
	}

	@Override
	public PageReader openReader(String runKey, int size) {
		Keys keys = Keys.forRun(runKey);
		byte[] slots = bytes(keys.slots());
		RedisConnection connection = redis.getRequiredConnectionFactory().getConnection();
		try {
			byte[] next = connection.hashCommands().hGet(slots, NEXT_SLOT);
			Long present = connection.keyCommands().exists(bytes(keys.primary()), bytes(keys.overflow()));
			if (next == null || present == null || present != 2) {
				throw mismatch("Redis 요율별 HSCAN 집계 키 누락");
			}
			int slotCount = parseSlot(next);
			List<String> recordKeys = List.of(keys.primary(), keys.overflow());
			ScanOptions options = ScanOptions.scanOptions().count(size).build();
			Cursor<Map.Entry<byte[], byte[]>> cursor = connection.hashCommands().hScan(slots, options);
			try {
				return new SettlementRedisFeeScanPageReader(
					connection, cursor, slotCount, size, orderBySettlementId,
					arguments -> redis.execute(PAGE, RedisSerializer.byteArray(), RedisSerializer.byteArray(),
						recordKeys, arguments)
				);
			} catch (RuntimeException | Error exception) {
				closeAfterFailure(cursor::close, exception);
				throw exception;
			}
		} catch (RuntimeException | Error exception) {
			closeAfterFailure(connection::close, exception);
			throw exception;
		}
	}

	private void closeAfterFailure(Runnable close, Throwable failure) {
		try {
			close.run();
		} catch (RuntimeException exception) {
			failure.addSuppressed(exception);
		}
	}

	@Override
	public void close(String runKey) {
		redis.unlink(Keys.forRun(runKey).all());
	}

	private record Keys(String slots, String primary, String overflow) {

		static Keys forRun(String runKey) {
			String prefix = "settlement:aggregation:{" + runKey + "}:fee-scan-";
			return new Keys(prefix + "slots", prefix + "primary", prefix + "overflow");
		}

		List<String> all() {
			return List.of(slots, primary, overflow);
		}
	}
}
