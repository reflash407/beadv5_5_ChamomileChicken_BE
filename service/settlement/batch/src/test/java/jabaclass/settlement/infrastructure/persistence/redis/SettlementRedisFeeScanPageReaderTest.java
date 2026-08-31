package jabaclass.settlement.infrastructure.persistence.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.Cursor;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;

class SettlementRedisFeeScanPageReaderTest {

	@Test
	void skipsASlotRepeatedAcrossPagesAndReadsAllRatesForEachSettlement() {
		UUID first = UUID.randomUUID();
		UUID second = UUID.randomUUID();
		UUID last = UUID.randomUUID();
		Cursor<Map.Entry<byte[], byte[]>> cursor = cursor(List.of(
			Map.entry(bytes("~next"), bytes("3")), slot(first, 2), slot(second, 0),
			slot(first, 2), slot(last, 1)
		));
		RedisConnection connection = mock(RedisConnection.class);
		Queue<List<String>> positions = new ArrayDeque<>();
		positions.add(List.of("2", "0"));
		positions.add(List.of("1"));
		try (SettlementRedisFeeScanPageReader reader = new SettlementRedisFeeScanPageReader(
			connection, cursor, 3, 2, false, arguments -> {
				List<String> request = Arrays.stream(arguments)
					.map(argument -> new String((byte[]) argument, StandardCharsets.UTF_8))
					.toList();
				assertThat(request).isEqualTo(positions.remove());
				if (request.size() == 2) {
					return ByteBuffer.allocate(84)
						.put(record(40000, 246, 8, 2, 1))
						.put(record(60000, -100, -6, 1, 0))
						.put(record(0, 500, 0, 1, 0))
						.array();
				}
				return record(-1, 700, 21, 0xffffffff, 0);
			}
		)) {
			List<SettlementAggregationTotals> firstPage = reader.readNextPage();
			assertThat(firstPage).extracting(SettlementAggregationTotals::settlementId)
				.containsExactly(first, second);
			SettlementAggregationTotals mixed = firstPage.getFirst();
			assertThat(mixed.net()).isEqualByComparingTo("1.44");
			assertThat(mixed.count()).isEqualTo(3);
			assertThat(mixed.feeLines()).containsExactly(
				new SettlementFeeLine(40000, new BigDecimal("2.46"), new BigDecimal("0.08"), 2),
				new SettlementFeeLine(60000, new BigDecimal("-1.00"), new BigDecimal("-0.06"), 1)
			);
			assertThat(reader.readNextPage()).singleElement().satisfies(total -> {
				assertThat(total.settlementId()).isEqualTo(last);
				assertThat(total.count()).isEqualTo(4_294_967_295L);
				assertThat(total.feeLines().getFirst().rateMicros()).isEqualTo(-1);
			});
			assertThat(reader.readNextPage()).isEmpty();
			assertThat(positions).isEmpty();
		}
		verify(cursor).close();
		verify(connection).close();
	}

	@Test
	void readsAllSlotsInPostgresUuidOrderAcrossPages() {
		UUID first = UUID.fromString("00000000-0000-0000-7fff-ffffffffffff");
		UUID second = UUID.fromString("00000000-0000-0000-8000-000000000000");
		UUID third = UUID.fromString("7fffffff-ffff-ffff-ffff-ffffffffffff");
		UUID last = UUID.fromString("80000000-0000-0000-0000-000000000000");
		Cursor<Map.Entry<byte[], byte[]>> cursor = cursor(List.of(
			slot(last, 0), slot(third, 1), slot(last, 0), slot(first, 2), slot(second, 3)
		));
		Queue<List<String>> requests = new ArrayDeque<>(List.of(List.of("2", "3"), List.of("1", "0")));
		try (SettlementRedisFeeScanPageReader reader = new SettlementRedisFeeScanPageReader(
			mock(RedisConnection.class), cursor, 4, 2, true, arguments -> {
				List<String> positions = Arrays.stream(arguments)
					.map(argument -> new String((byte[])argument, StandardCharsets.UTF_8))
					.toList();
				assertThat(positions).isEqualTo(requests.remove());
				ByteBuffer result = ByteBuffer.allocate(56);
				for (String position : positions) {
					result.put(record(40000, 100 + Integer.parseInt(position), 4, 1, 0));
				}
				return result.array();
			}
		)) {
			List<SettlementAggregationTotals> firstPage = reader.readNextPage();
			assertThat(firstPage).extracting(SettlementAggregationTotals::settlementId)
				.containsExactly(first, second);
			assertThat(firstPage).extracting(SettlementAggregationTotals::net)
				.containsExactly(new BigDecimal("0.98"), new BigDecimal("0.99"));
			List<SettlementAggregationTotals> lastPage = reader.readNextPage();
			assertThat(lastPage).extracting(SettlementAggregationTotals::settlementId)
				.containsExactly(third, last);
			assertThat(lastPage).extracting(SettlementAggregationTotals::net)
				.containsExactly(new BigDecimal("0.97"), new BigDecimal("0.96"));
			assertThat(reader.readNextPage()).isEmpty();
			assertThat(requests).isEmpty();
		}
	}

	@Test
	void rejectsAnIncompleteRedisFeeChain() {
		Cursor<Map.Entry<byte[], byte[]>> cursor = cursor(List.of(slot(UUID.randomUUID(), 0)));
		try (SettlementRedisFeeScanPageReader reader = new SettlementRedisFeeScanPageReader(
			mock(RedisConnection.class), cursor, 1, 2, false, arguments -> record(40000, 100, 4, 1, 1)
		)) {
			assertThatThrownBy(reader::readNextPage).isInstanceOf(BusinessException.class);
		}
	}

	@SuppressWarnings("unchecked")
	private Cursor<Map.Entry<byte[], byte[]>> cursor(List<Map.Entry<byte[], byte[]>> entries) {
		Cursor<Map.Entry<byte[], byte[]>> cursor = mock(Cursor.class);
		Iterator<Map.Entry<byte[], byte[]>> iterator = entries.iterator();
		when(cursor.hasNext()).thenAnswer(call -> iterator.hasNext());
		when(cursor.next()).thenAnswer(call -> iterator.next());
		return cursor;
	}

	private Map.Entry<byte[], byte[]> slot(UUID id, int position) {
		byte[] uuid = ByteBuffer.allocate(16)
			.putLong(id.getMostSignificantBits())
			.putLong(id.getLeastSignificantBits())
			.array();
		return Map.entry(uuid, bytes(Integer.toString(position)));
	}

	private byte[] bytes(String value) {
		return value.getBytes(StandardCharsets.UTF_8);
	}

	private byte[] record(int rate, long base, long fee, int count, int next) {
		return ByteBuffer.allocate(28).putInt(rate).putLong(base).putLong(fee).putInt(count).putInt(next).array();
	}
}
