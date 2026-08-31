package jabaclass.settlement.infrastructure.persistence.redis;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.lettuce.LettuceConnection;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.output.IntegerListOutput;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;

public final class SettlementRedisBitfieldScanCalculationAggregator extends SettlementRedisBitfieldCalculationAggregator {

	private static final byte[] GET = bytes("GET");
	private static final byte[] I64 = bytes("i64");

	public SettlementRedisBitfieldScanCalculationAggregator(StringRedisTemplate redis) {
		super(redis, 0);
	}

	@Override
	public PageReader openReader(String runKey, int size) {
		RedisConnection connection = redis.getRequiredConnectionFactory().getConnection();
		try {
			if (!(connection instanceof LettuceConnection lettuce)) {
				throw mismatch("Redis BITFIELD_RO 조회에는 Lettuce 연결이 필요합니다.");
			}
			int count = slotCount(lettuce, runKey);
			Cursor<Map.Entry<byte[], byte[]>> cursor =
				lettuce.hashCommands().hScan(bytes(slotsKey(runKey)), ScanOptions.scanOptions().count(size).build());
			return new ScanPageReader(lettuce, cursor, bytes(totalsKey(runKey)), count, size);
		} catch (RuntimeException exception) {
			connection.close();
			throw exception;
		}
	}

	private class ScanPageReader implements PageReader {
		private final LettuceConnection connection;
		private final Cursor<Map.Entry<byte[], byte[]>> cursor;
		private final byte[] totalsKey;
		private final int slotCount;
		private final int pageSize;
		private final BitSet seen;

		ScanPageReader(LettuceConnection connection, Cursor<Map.Entry<byte[], byte[]>> cursor, byte[] totalsKey,
			int slotCount, int pageSize) {
			this.connection = connection;
			this.cursor = cursor;
			this.totalsKey = totalsKey;
			this.slotCount = slotCount;
			this.pageSize = pageSize;
			seen = new BitSet(slotCount);
		}

		@Override
		public List<SettlementAggregationTotals> readNextPage() {
			List<Slot> page = new ArrayList<>(pageSize);
			while (page.size() < pageSize && cursor.hasNext()) {
				Map.Entry<byte[], byte[]> entry = cursor.next();
				if (Arrays.equals(entry.getKey(), NEXT_SLOT)) {
					continue;
				}
				int slot = parseSlot(entry.getValue());
				if (slot >= slotCount || entry.getKey().length != UUID_BYTES) {
					throw mismatch("Redis BITFIELD 정산 위치 불일치");
				}
				if (!seen.get(slot)) {
					seen.set(slot);
					page.add(new Slot(readUuid(ByteBuffer.wrap(entry.getKey())), slot));
				}
			}
			if (page.size() < pageSize && seen.cardinality() != slotCount) {
				throw mismatch("Redis BITFIELD 정산 위치 누락");
			}
			return page.isEmpty() ? List.of() : readTotals(page);
		}

		private List<SettlementAggregationTotals> readTotals(List<Slot> page) {
			byte[][] arguments = new byte[1 + page.size() * TOTAL_COUNT * 3][];
			arguments[0] = totalsKey;
			int argumentIndex = 1;
			for (Slot slot : page) {
				long firstBit = (long)slot.position() * TOTAL_BYTES * Byte.SIZE;
				for (int field = 0; field < TOTAL_COUNT; field++) {
					arguments[argumentIndex++] = GET;
					arguments[argumentIndex++] = I64;
					arguments[argumentIndex++] = bytes(firstBit + (long)field * Long.SIZE);
				}
			}

			IntegerListOutput<byte[], byte[]> output = new IntegerListOutput<>(ByteArrayCodec.INSTANCE);
			connection.execute("BITFIELD_RO", output, arguments);
			List<Long> values = output.get();
			if (values.size() != page.size() * TOTAL_COUNT) {
				throw mismatch("Redis BITFIELD_RO 응답 필드 수 불일치");
			}

			List<SettlementAggregationTotals> results = new ArrayList<>(page.size());
			int valueIndex = 0;
			for (Slot slot : page) {
				results.add(totals(slot.id(), values.get(valueIndex++), values.get(valueIndex++),
					values.get(valueIndex++)));
			}
			return results;
		}

		@Override
		public void close() {
			try {
				cursor.close();
			} finally {
				connection.close();
			}
		}
	}

	private record Slot(UUID id, int position) {
	}
}
