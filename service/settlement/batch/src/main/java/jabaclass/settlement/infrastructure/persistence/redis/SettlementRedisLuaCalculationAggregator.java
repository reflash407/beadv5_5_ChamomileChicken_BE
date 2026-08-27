package jabaclass.settlement.infrastructure.persistence.redis;

import java.util.List;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.SettlementCalculationForAggregation;

public final class SettlementRedisLuaCalculationAggregator extends SettlementRedisCalculationAggregator {

	private static final RedisScript<Long> INCREMENT = RedisScript.of(
		new ClassPathResource("redis/settlement-aggregation-increment.lua"), Long.class);
	private static final int ARGUMENTS_PER_ROW = 4;

	public SettlementRedisLuaCalculationAggregator(StringRedisTemplate redis) {
		super(redis);
	}

	@Override
	public void append(String runKey, List<? extends SettlementCalculationForAggregation> batch) {
		String[] arguments = new String[batch.size() * ARGUMENTS_PER_ROW];
		int index = 0;
		for (SettlementCalculationForAggregation row : batch) {
			arguments[index++] = row.settlementId().toString();
			arguments[index++] = Long.toString(minorUnits(row.gross()));
			arguments[index++] = Long.toString(minorUnits(row.fee()));
			arguments[index++] = Long.toString(minorUnits(row.net()));
		}
		Long processed = redis.execute(INCREMENT, List.of(totalsKey(runKey), settlementIdsKey(runKey)),
			(Object[])arguments);
		if (processed == null || processed != batch.size()) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_AGGREGATION_MISMATCH, "Redis Lua 누적 건수 불일치");
		}
	}
}
