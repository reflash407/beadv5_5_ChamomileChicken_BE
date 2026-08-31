package jabaclass.settlement.infrastructure.persistence.redis;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;

public final class SettlementRedisBitfieldRangeCalculationAggregator extends SettlementRedisBitfieldCalculationAggregator {

	private static final int RECORD_BYTES = UUID_BYTES + TOTAL_BYTES;

	public SettlementRedisBitfieldRangeCalculationAggregator(StringRedisTemplate redis) {
		super(redis, UUID_BYTES);
	}

	@Override
	public PageReader openReader(String runKey, int size) {
		Integer count = redis.execute((RedisCallback<Integer>)connection -> slotCount(connection, runKey));
		if (count == null) {
			throw mismatch("Redis BITFIELD 집계 건수 누락");
		}

		byte[] key = bytes(totalsKey(runKey));
		return new PageReader() {
			private int nextSlot;

			@Override
			public List<SettlementAggregationTotals> readNextPage() {
				int rows = Math.min(size, count - nextSlot);
				if (rows == 0) {
					return List.of();
				}
				List<SettlementAggregationTotals> page = readRange(key, nextSlot, rows);
				nextSlot += rows;
				return page;
			}
		};
	}

	private List<SettlementAggregationTotals> readRange(byte[] key, int firstSlot, int rows) {
		long start = (long)firstSlot * RECORD_BYTES;
		long length = (long)rows * RECORD_BYTES;
		byte[] data = redis.execute((RedisCallback<byte[]>)connection ->
			connection.stringCommands().getRange(key, start, start + length - 1));
		if (data == null || data.length != length) {
			throw mismatch("Redis GETRANGE 집계 레코드 누락");
		}

		ByteBuffer records = ByteBuffer.wrap(data);
		List<SettlementAggregationTotals> results = new ArrayList<>(rows);
		while (records.hasRemaining()) {
			UUID id = readUuid(records);
			results.add(totals(id, records.getLong(), records.getLong(), records.getLong()));
		}
		return results;
	}
}
