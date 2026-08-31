package jabaclass.settlement.infrastructure.persistence.redis;

import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.NEXT_SLOT;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.UUID_BYTES;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.bytes;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.mismatch;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldCalculationAggregator.parseSlot;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.Cursor;

import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;
import jabaclass.settlement.domain.repository.SettlementAggregationBuffer;

final class SettlementRedisFeeScanPageReader implements SettlementAggregationBuffer.PageReader {

	private static final int FEE_BYTES = 3 * Integer.BYTES + 2 * Long.BYTES;

	private final RedisConnection connection;
	private final Cursor<Map.Entry<byte[], byte[]>> cursor;
	private final int slotCount;
	private final int pageSize;
	private final Function<Object[], byte[]> fetchRecords;
	private final BitSet seen;
	private final List<Slot> orderedSlots;
	private int nextOrderedSlot;

	SettlementRedisFeeScanPageReader(
		RedisConnection connection,
		Cursor<Map.Entry<byte[], byte[]>> cursor,
		int slotCount,
		int pageSize,
		boolean orderBySettlementId,
		Function<Object[], byte[]> fetchRecords
	) {
		this.connection = connection;
		this.cursor = cursor;
		this.slotCount = slotCount;
		this.pageSize = pageSize;
		this.fetchRecords = fetchRecords;
		this.seen = new BitSet(slotCount);
		this.orderedSlots = orderBySettlementId ? readOrderedSlots() : null;
	}

	@Override
	public List<SettlementAggregationTotals> readNextPage() {
		List<Slot> page = readSlots();
		if (page.isEmpty()) {
			return List.of();
		}
		Object[] positions = page.stream().map(slot -> bytes(slot.index())).toArray();
		return decode(page, fetchRecords.apply(positions));
	}

	private List<Slot> readSlots() {
		if (orderedSlots != null) {
			int end = nextOrderedSlot + Math.min(pageSize, orderedSlots.size() - nextOrderedSlot);
			List<Slot> page = orderedSlots.subList(nextOrderedSlot, end);
			nextOrderedSlot = end;
			return page;
		}
		List<Slot> page = new ArrayList<>(pageSize);
		Slot slot;
		while (page.size() < pageSize && (slot = nextSlot()) != null) {
			page.add(slot);
		}
		return page;
	}

	private List<Slot> readOrderedSlots() {
		List<Slot> slots = new ArrayList<>(slotCount);
		Slot slot;
		while ((slot = nextSlot()) != null) {
			slots.add(slot);
		}
		slots.sort(Slot.BY_SETTLEMENT_ID);
		return slots;
	}

	private Slot nextSlot() {
		while (cursor.hasNext()) {
			Map.Entry<byte[], byte[]> entry = cursor.next();
			if (Arrays.equals(entry.getKey(), NEXT_SLOT)) {
				continue;
			}
			int slot = parseSlot(entry.getValue());
			if (slot >= slotCount || entry.getKey().length != UUID_BYTES) {
				throw mismatch("Redis 요율별 HSCAN 정산 위치 불일치");
			}
			if (!seen.get(slot)) {
				seen.set(slot);
				ByteBuffer id = ByteBuffer.wrap(entry.getKey());
				return new Slot(id.getLong(), id.getLong(), slot);
			}
		}
		if (seen.cardinality() != slotCount) {
			throw mismatch("Redis 요율별 HSCAN 정산 위치 누락");
		}
		return null;
	}

	private List<SettlementAggregationTotals> decode(List<Slot> slots, byte[] bytes) {
		if (bytes == null || bytes.length % FEE_BYTES != 0) {
			throw mismatch("Redis 요율별 HSCAN 결과 레코드 불일치");
		}
		ByteBuffer records = ByteBuffer.wrap(bytes);
		List<SettlementAggregationTotals> totals = new ArrayList<>(slots.size());
		for (Slot slot : slots) {
			totals.add(decodeSettlement(new UUID(slot.idHigh(), slot.idLow()), records));
		}
		if (records.hasRemaining()) {
			throw mismatch("Redis 요율별 HSCAN 결과에 초과 레코드가 있습니다.");
		}
		return totals;
	}

	private SettlementAggregationTotals decodeSettlement(UUID id, ByteBuffer records) {
		List<SettlementFeeLine> lines = new ArrayList<>();
		BigDecimal base = BigDecimal.ZERO;
		BigDecimal fee = BigDecimal.ZERO;
		long count = 0;
		int nextLink;
		do {
			if (records.remaining() < FEE_BYTES) {
				throw mismatch("Redis 요율별 HSCAN 결과 레코드 누락");
			}
			SettlementFeeLine line = new SettlementFeeLine(
				records.getInt(), BigDecimal.valueOf(records.getLong(), 2),
				BigDecimal.valueOf(records.getLong(), 2), Integer.toUnsignedLong(records.getInt())
			);
			if (line.count() == 0) {
				throw mismatch("Redis 요율별 HSCAN 결과 거래 수 누락");
			}
			nextLink = records.getInt();
			lines.add(line);
			base = base.add(line.base());
			fee = fee.add(line.fee());
			count = Math.addExact(count, line.count());
		} while (nextLink != 0);
		return new SettlementAggregationTotals(id, base, fee, base.subtract(fee), count, lines);
	}

	@Override
	public void close() {
		try {
			cursor.close();
		} finally {
			connection.close();
		}
	}

	private record Slot(long idHigh, long idLow, int index) {

		// PostgreSQL compares UUIDs bytewise in unsigned order.
		private static final Comparator<Slot> BY_SETTLEMENT_ID = (left, right) -> {
			int high = Long.compareUnsigned(left.idHigh(), right.idHigh());
			return high == 0 ? Long.compareUnsigned(left.idLow(), right.idLow()) : high;
		};
	}
}
