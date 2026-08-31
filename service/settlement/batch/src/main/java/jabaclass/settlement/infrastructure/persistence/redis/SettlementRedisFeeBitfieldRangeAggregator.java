package jabaclass.settlement.infrastructure.persistence.redis;

import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.NEXT_SLOT;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.UUID_BYTES;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.bytes;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.mismatch;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.parseSlot;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.readUuid;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.slotsKey;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.totalsKey;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.RedisSerializer;

import jabaclass.settlement.domain.model.SettlementCalculationForAggregation;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;
import jabaclass.settlement.domain.repository.SettlementAggregationBuffer;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class SettlementRedisFeeBitfieldRangeAggregator implements SettlementAggregationBuffer {

	private static final int FEE_BYTES = 4 * Long.BYTES + Integer.BYTES;
	private static final int SETTLEMENT_BYTES = UUID_BYTES + FEE_BYTES;
	private static final Duration KEY_TTL = Duration.ofHours(24);
	private static final RedisScript<Long> INCREMENT = RedisScript.of(
		new ClassPathResource("redis/settlement-aggregation-fee-range.lua"), Long.class);
	private static final RedisScript<byte[]> PAGE = RedisScript.of(
		new ClassPathResource("redis/settlement-aggregation-fee-range-page.lua"), byte[].class);

	private final StringRedisTemplate redis;

	@Override
	public void open(String runKey) {
		byte[] slots = bytes(slotsKey(runKey));
		byte[] settlements = bytes(totalsKey(runKey));
		byte[] overflow = bytes(overflowKey(runKey));
		redis.execute((RedisCallback<Void>) connection -> {
			connection.multi();
			connection.hashCommands().hSet(slots, NEXT_SLOT, bytes(0));
			connection.stringCommands().set(settlements, new byte[0]);
			connection.stringCommands().set(overflow, new byte[0]);
			connection.keyCommands().expire(slots, KEY_TTL);
			connection.keyCommands().expire(settlements, KEY_TTL);
			connection.keyCommands().expire(overflow, KEY_TTL);
			List<Object> replies = connection.exec();
			if (replies == null || replies.size() != 6
				|| !replies.subList(3, 6).stream().allMatch(Boolean.TRUE::equals)) {
				throw mismatch("Redis 요율 집계 키 초기화 실패");
			}
			return null;
		});
	}

	@Override
	public void append(String runKey, List<? extends SettlementCalculationForAggregation> rows) {
		byte[][] arguments = new byte[rows.size() * 4][];
		int index = 0;
		for (SettlementCalculationForAggregation row : rows) {
			UUID id = row.settlementId();
			arguments[index++] = ByteBuffer.allocate(UUID_BYTES)
				.putLong(id.getMostSignificantBits())
				.putLong(id.getLeastSignificantBits())
				.array();
			arguments[index++] = bytes(SettlementFeeLine.rateMicros(row.appliedFeeRate()));
			arguments[index++] = bytes(SettlementRedisCalculationAggregator.minorUnits(row.gross()));
			arguments[index++] = bytes(SettlementRedisCalculationAggregator.minorUnits(row.fee()));
		}
		Long processed = redis.execute(INCREMENT, RedisSerializer.byteArray(), null,
			List.of(slotsKey(runKey), totalsKey(runKey), overflowKey(runKey)), (Object[]) arguments);
		if (processed == null || processed != rows.size()) {
			throw mismatch("Redis 요율 집계 건수 불일치");
		}
	}

	@Override
	public PageReader openReader(String runKey, int size) {
		List<String> keys = List.of(totalsKey(runKey), overflowKey(runKey));
		Integer count = redis.execute((RedisCallback<Integer>) connection -> {
			byte[] nextSlot = connection.hashCommands().hGet(bytes(slotsKey(runKey)), NEXT_SLOT);
			Long present = connection.keyCommands().exists(bytes(keys.getFirst()), bytes(keys.getLast()));
			if (nextSlot == null || present == null || present != keys.size()) {
				throw mismatch("Redis 요율 집계 키 누락");
			}
			return parseSlot(nextSlot);
		});
		if (count == null) {
			throw mismatch("Redis 요율 집계 정산 수 누락");
		}

		return new PageReader() {
			private int nextSlot;

			@Override
			public List<SettlementAggregationTotals> readNextPage() {
				int rows = Math.min(size, count - nextSlot);
				if (rows == 0) {
					return List.of();
				}
				byte[] response = redis.execute(PAGE, RedisSerializer.byteArray(), RedisSerializer.byteArray(),
					keys, bytes(nextSlot), bytes(rows));
				List<SettlementAggregationTotals> totals = decodePage(response, rows);
				nextSlot += rows;
				return totals;
			}
		};
	}

	@Override
	public void close(String runKey) {
		redis.unlink(List.of(slotsKey(runKey), totalsKey(runKey), overflowKey(runKey)));
	}

	private List<SettlementAggregationTotals> decodePage(byte[] response, int rows) {
		int primaryBytes = Math.multiplyExact(SETTLEMENT_BYTES, rows);
		if (response == null || response.length < primaryBytes) {
			throw mismatch("Redis 요율 집계 페이지 누락");
		}
		ByteBuffer primary = ByteBuffer.wrap(response, 0, primaryBytes);
		ByteBuffer overflow = ByteBuffer.wrap(response, primaryBytes, response.length - primaryBytes);
		List<SettlementAggregationTotals> totals = new ArrayList<>(rows);
		while (primary.hasRemaining()) {
			totals.add(decodeSettlement(primary, overflow));
		}
		if (overflow.hasRemaining()) {
			throw mismatch("Redis 요율 집계 추가 레코드 불일치");
		}
		return totals;
	}

	private SettlementAggregationTotals decodeSettlement(ByteBuffer primary, ByteBuffer overflow) {
		UUID id = readUuid(primary);
		List<SettlementFeeLine> lines = new ArrayList<>();
		BigDecimal base = BigDecimal.ZERO;
		BigDecimal fee = BigDecimal.ZERO;
		long count = 0;
		ByteBuffer records = primary;
		int nextLink;
		do {
			if (records.remaining() < FEE_BYTES) {
				throw mismatch("Redis 요율 집계 레코드 누락");
			}
			SettlementFeeLine line = new SettlementFeeLine(
				records.getLong(), BigDecimal.valueOf(records.getLong(), 2),
				BigDecimal.valueOf(records.getLong(), 2), records.getLong()
			);
			if (line.count() <= 0) {
				throw mismatch("Redis 요율 집계 거래 수 누락");
			}
			nextLink = records.getInt();
			lines.add(line);
			base = base.add(line.base());
			fee = fee.add(line.fee());
			count = Math.addExact(count, line.count());
			records = overflow;
		} while (nextLink != 0);
		return new SettlementAggregationTotals(id, base, fee, base.subtract(fee), count, lines);
	}

	private static String overflowKey(String runKey) {
		return "settlement:aggregation:{" + runKey + "}:bitfield-fee-overflow";
	}
}
