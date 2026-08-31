package jabaclass.settlement.infrastructure.persistence.redis;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.repository.SettlementAggregationBuffer;

public abstract class SettlementRedisCalculationAggregator implements SettlementAggregationBuffer {

	private static final int AMOUNT_SCALE = 2;
	private static final Duration KEY_TTL = Duration.ofHours(24);
	private static final String MARKER = "~";
	protected static final StringRedisSerializer STRINGS = StringRedisSerializer.UTF_8;
	protected final StringRedisTemplate redis;
	private final boolean storesNet;
	private final List<String> totalFields;

	protected SettlementRedisCalculationAggregator(StringRedisTemplate redis) {
		this(redis, true);
	}

	protected SettlementRedisCalculationAggregator(StringRedisTemplate redis, boolean storesNet) {
		this.redis = redis;
		this.storesNet = storesNet;
		totalFields = storesNet ? List.of("gross", "fee", "net", "count") : List.of("gross", "fee", "count");
	}

	@Override
	public void open(String runKey) {
		redis.execute((RedisCallback<Void>)connection -> {
			byte[] totals = STRINGS.serialize(totalsKey(runKey));
			byte[] settlementIds = STRINGS.serialize(settlementIdsKey(runKey));
			byte[] marker = STRINGS.serialize(MARKER);
			connection.multi();
			connection.hashCommands().hSet(totals, marker, marker);
			connection.zSetCommands().zAdd(settlementIds, 0, marker);
			connection.keyCommands().expire(totals, KEY_TTL);
			connection.keyCommands().expire(settlementIds, KEY_TTL);
			List<Object> replies = connection.exec();
			if (replies == null || replies.size() != 4 || replies.subList(2, 4).contains(false)) {
				throw mismatch("Redis 집계 키 초기화 실패");
			}
			return null;
		});
	}

	@Override
	public PageReader openReader(String runKey, int size) {
		return new PageReader() {
			private UUID lastSettlementId;

			@Override
			public List<SettlementAggregationTotals> readNextPage() {
				List<SettlementAggregationTotals> page = read(runKey, lastSettlementId, size);
				if (!page.isEmpty()) {
					lastSettlementId = page.getLast().settlementId();
				}
				return page;
			}
		};
	}

	private List<SettlementAggregationTotals> read(String runKey, UUID afterSettlementId, int size) {
		String indexKey = settlementIdsKey(runKey);
		if (redis.opsForZSet().score(indexKey, MARKER) == null) {
			throw mismatch("Redis 정산 ID 인덱스 누락");
		}
		Range<String> range = Range.of(afterSettlementId == null ? Range.Bound.unbounded()
			: Range.Bound.exclusive(afterSettlementId.toString()), Range.Bound.exclusive(MARKER));
		Set<String> settlementIds = redis.opsForZSet().rangeByLex(indexKey, range, Limit.limit().count(size));
		List<String> fields = new ArrayList<>(1 + settlementIds.size() * totalFields.size());
		fields.add(MARKER);
		for (String settlementId : settlementIds) {
			for (String name : totalFields) {
				fields.add(settlementId + ":" + name);
			}
		}
		List<String> values = redis.<String, String>opsForHash().multiGet(totalsKey(runKey), fields);
		if (values == null || values.size() != fields.size() || !MARKER.equals(values.getFirst())) {
			throw mismatch("Redis 정산 합계 누락");
		}
		List<SettlementAggregationTotals> result = new ArrayList<>(settlementIds.size());
		int index = 1;
		for (String settlementId : settlementIds) {
			BigDecimal gross = amount(values.get(index++));
			BigDecimal fee = amount(values.get(index++));
			BigDecimal net = storesNet ? amount(values.get(index++)) : null;
			String count = values.get(index++);
			if (count == null || gross == null || fee == null || (storesNet && net == null)) {
				throw mismatch("Redis 집계 누락. settlementId=" + settlementId);
			}
			result.add(new SettlementAggregationTotals(
				UUID.fromString(settlementId), gross, fee, storesNet ? net : gross.subtract(fee), Long.parseLong(count)
			));
		}
		return result;
	}

	@Override
	public void close(String runKey) {
		redis.unlink(List.of(totalsKey(runKey), settlementIdsKey(runKey)));
	}

	protected static String totalsKey(String runKey) {
		return "settlement:aggregation:{" + runKey + "}:totals";
	}

	protected static String settlementIdsKey(String runKey) {
		return "settlement:aggregation:{" + runKey + "}:settlement-ids";
	}

	protected static long minorUnits(BigDecimal amount) {
		try {
			return amount.movePointRight(AMOUNT_SCALE).longValueExact();
		} catch (ArithmeticException e) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_AGGREGATION_MISMATCH, e);
		}
	}

	private static BigDecimal amount(String value) {
		return value == null ? null : BigDecimal.valueOf(Long.parseLong(value), AMOUNT_SCALE);
	}

	private static BusinessException mismatch(String detail) {
		return new BusinessException(SettlementErrorCode.SETTLEMENT_AGGREGATION_MISMATCH, detail);
	}
}
