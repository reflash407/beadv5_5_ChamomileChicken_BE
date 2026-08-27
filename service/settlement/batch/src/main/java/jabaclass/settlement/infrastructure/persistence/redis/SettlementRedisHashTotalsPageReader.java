package jabaclass.settlement.infrastructure.persistence.redis;

import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisLuaHashCalculationAggregator.isMarker;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisLuaHashCalculationAggregator.mismatch;
import static jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisLuaHashCalculationAggregator.readId;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisHashCommands;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.repository.SettlementAggregationBuffer.PageReader;

final class SettlementRedisHashTotalsPageReader implements PageReader {

	private static final int AMOUNT_SCALE = 2;

	private final StringRedisTemplate redis;
	private final RedisConnection connection;
	private final Cursor<Map.Entry<byte[], byte[]>> cursor;
	private final byte[] grossKey;
	private final byte[] feeKey;
	private final long settlementCount;
	private final int pageSize;
	private final Set<UUID> seen = new HashSet<>();

	SettlementRedisHashTotalsPageReader(StringRedisTemplate redis, RedisConnection connection,
		Cursor<Map.Entry<byte[], byte[]>> cursor, byte[] grossKey, byte[] feeKey, long settlementCount, int pageSize) {
		this.redis = redis;
		this.connection = connection;
		this.cursor = cursor;
		this.grossKey = grossKey;
		this.feeKey = feeKey;
		this.settlementCount = settlementCount;
		this.pageSize = pageSize;
	}

	@Override
	public List<SettlementAggregationTotals> readNextPage() {
		List<CountedSettlement> page = new ArrayList<>(pageSize);
		while (page.size() < pageSize && cursor.hasNext()) {
			Map.Entry<byte[], byte[]> entry = cursor.next();
			if (isMarker(entry.getKey())) {
				continue;
			}
			UUID id = readId(entry.getKey());
			if (seen.add(id)) {
				long count = integer(entry.getValue());
				if (count <= 0) {
					throw mismatch("Redis 정산 집계 건수가 양수가 아닙니다. settlementId=" + id);
				}
				page.add(new CountedSettlement(id, entry.getKey(), count));
			}
		}
		if (page.size() < pageSize && seen.size() != settlementCount) {
			throw mismatch("Redis 정산 합계 Hash 결과 건수 불일치");
		}
		return page.isEmpty() ? List.of() : readAmounts(page);
	}

	private List<SettlementAggregationTotals> readAmounts(List<CountedSettlement> page) {
		byte[][] fields = page.stream().map(CountedSettlement::field).toArray(byte[][]::new);
		List<Object> replies = redis.executePipelined((RedisCallback<Void>)pipeline -> {
			RedisHashCommands hashes = pipeline.hashCommands();
			hashes.hMGet(grossKey, fields);
			hashes.hMGet(feeKey, fields);
			return null;
		}, RedisSerializer.byteArray());
		if (replies.size() != 2) {
			throw mismatch("Redis 정산 합계 Hash 일괄 조회 실패");
		}
		List<?> grossValues = values(replies.get(0), page.size());
		List<?> feeValues = values(replies.get(1), page.size());
		List<SettlementAggregationTotals> results = new ArrayList<>(page.size());
		for (int index = 0; index < page.size(); index++) {
			CountedSettlement row = page.get(index);
			BigDecimal gross = BigDecimal.valueOf(integer(grossValues.get(index)), AMOUNT_SCALE);
			BigDecimal fee = BigDecimal.valueOf(integer(feeValues.get(index)), AMOUNT_SCALE);
			results.add(new SettlementAggregationTotals(row.id(), gross, fee, gross.subtract(fee), row.count()));
		}
		return results;
	}

	private static List<?> values(Object response, int size) {
		if (!(response instanceof List<?> values) || values.size() != size) {
			throw mismatch("Redis 정산 합계 Hash 응답 필드 수 불일치");
		}
		return values;
	}

	private static long integer(Object value) {
		if (!(value instanceof byte[] bytes)) {
			throw mismatch("Redis 정산 합계 Hash 값 누락");
		}
		try {
			return Long.parseLong(StringRedisSerializer.UTF_8.deserialize(bytes));
		} catch (NumberFormatException exception) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_AGGREGATION_MISMATCH, exception);
		}
	}

	@Override
	public void close() {
		try {
			cursor.close();
		} finally {
			connection.close();
		}
	}

	private record CountedSettlement(UUID id, byte[] field, long count) {
	}
}
