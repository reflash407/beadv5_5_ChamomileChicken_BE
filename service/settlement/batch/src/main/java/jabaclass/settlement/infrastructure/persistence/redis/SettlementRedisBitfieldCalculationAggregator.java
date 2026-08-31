package jabaclass.settlement.infrastructure.persistence.redis;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.SettlementCalculationForAggregation;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.repository.SettlementAggregationBuffer;

/** 각 정산의 기준액, 수수료, 건수를 부호 있는 64비트 정수로 누적한다. */
public abstract class SettlementRedisBitfieldCalculationAggregator implements SettlementAggregationBuffer {

	protected static final int UUID_BYTES = 2 * Long.BYTES;
	protected static final int TOTAL_COUNT = 3;
	protected static final int TOTAL_BYTES = TOTAL_COUNT * Long.BYTES;
	protected static final byte[] NEXT_SLOT = StringRedisSerializer.UTF_8.serialize("~next");
	private static final Duration KEY_TTL = Duration.ofHours(24);
	private static final int AMOUNT_SCALE = 2;
	private static final int ARGUMENTS_PER_ROW = 3;
	private static final RedisScript<Long> INCREMENT = RedisScript.of(
		new ClassPathResource("redis/settlement-aggregation-bitfield.lua"), Long.class);

	protected final StringRedisTemplate redis;
	private final int uuidBytesInRecord;

	protected SettlementRedisBitfieldCalculationAggregator(StringRedisTemplate redis, int uuidBytesInRecord) {
		this.redis = redis;
		this.uuidBytesInRecord = uuidBytesInRecord;
	}

	@Override
	public void open(String runKey) {
		byte[] slots = bytes(slotsKey(runKey));
		byte[] totals = bytes(totalsKey(runKey));
		redis.execute((RedisCallback<Void>)connection -> {
			connection.multi();
			connection.hashCommands().hSet(slots, NEXT_SLOT, bytes(0));
			connection.stringCommands().set(totals, new byte[0]);
			connection.keyCommands().expire(slots, KEY_TTL);
			connection.keyCommands().expire(totals, KEY_TTL);
			List<Object> replies = connection.exec();
			if (replies == null || replies.size() != 4 || !Boolean.TRUE.equals(replies.get(2))
				|| !Boolean.TRUE.equals(replies.get(3))) {
				throw mismatch("Redis BITFIELD 집계 키 초기화 실패");
			}
			return null;
		});
	}

	@Override
	public void append(String runKey, List<? extends SettlementCalculationForAggregation> rows) {
		byte[][] arguments = new byte[1 + rows.size() * ARGUMENTS_PER_ROW][];
		arguments[0] = bytes(uuidBytesInRecord);
		int index = 1;
		for (SettlementCalculationForAggregation row : rows) {
			UUID id = row.settlementId();
			arguments[index++] = ByteBuffer.allocate(UUID_BYTES)
				.putLong(id.getMostSignificantBits())
				.putLong(id.getLeastSignificantBits())
				.array();
			arguments[index++] = bytes(SettlementRedisCalculationAggregator.minorUnits(row.gross()));
			arguments[index++] = bytes(SettlementRedisCalculationAggregator.minorUnits(row.fee()));
		}
		Long processed = redis.execute(INCREMENT, RedisSerializer.byteArray(), null,
			List.of(slotsKey(runKey), totalsKey(runKey)), (Object[])arguments);
		if (processed == null || processed != rows.size()) {
			throw mismatch("Redis BITFIELD 누적 건수 불일치");
		}
	}

	@Override
	public void close(String runKey) {
		redis.unlink(List.of(slotsKey(runKey), totalsKey(runKey)));
	}

	protected int slotCount(RedisConnection connection, String runKey) {
		byte[] count = connection.hashCommands().hGet(bytes(slotsKey(runKey)), NEXT_SLOT);
		if (count == null || !Boolean.TRUE.equals(connection.keyCommands().exists(bytes(totalsKey(runKey))))) {
			throw mismatch("Redis BITFIELD 집계 키 누락");
		}
		return parseSlot(count);
	}

	protected SettlementAggregationTotals totals(UUID id, long gross, long fee, long count) {
		if (count <= 0) {
			throw mismatch("Redis BITFIELD 집계 건수 누락. settlementId=" + id);
		}
		BigDecimal grossAmount = BigDecimal.valueOf(gross, AMOUNT_SCALE);
		BigDecimal feeAmount = BigDecimal.valueOf(fee, AMOUNT_SCALE);
		return new SettlementAggregationTotals(id, grossAmount, feeAmount, grossAmount.subtract(feeAmount), count);
	}

	protected static UUID readUuid(ByteBuffer buffer) {
		return new UUID(buffer.getLong(), buffer.getLong());
	}

	protected static int parseSlot(byte[] bytes) {
		try {
			int slot = Integer.parseInt(StringRedisSerializer.UTF_8.deserialize(bytes));
			if (slot < 0) {
				throw mismatch("Redis BITFIELD 정산 위치가 음수입니다.");
			}
			return slot;
		} catch (NumberFormatException exception) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_AGGREGATION_MISMATCH, exception);
		}
	}

	protected static byte[] bytes(long value) {
		return bytes(Long.toString(value));
	}

	protected static byte[] bytes(String value) {
		return StringRedisSerializer.UTF_8.serialize(value);
	}

	protected static String slotsKey(String runKey) {
		return key(runKey, "bitfield-slots");
	}

	protected static String totalsKey(String runKey) {
		return key(runKey, "bitfield-totals");
	}

	private static String key(String runKey, String suffix) {
		return "settlement:aggregation:{" + runKey + "}:" + suffix;
	}

	protected static BusinessException mismatch(String detail) {
		return new BusinessException(SettlementErrorCode.SETTLEMENT_AGGREGATION_MISMATCH, detail);
	}
}
