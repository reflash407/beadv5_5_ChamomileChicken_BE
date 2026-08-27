package jabaclass.settlement.infrastructure.persistence.redis;

import java.util.List;

import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.connection.RedisHashCommands;
import org.springframework.data.redis.connection.RedisZSetCommands;

import jabaclass.settlement.domain.model.SettlementCalculationForAggregation;

public final class SettlementRedisPipelineCalculationAggregator extends SettlementRedisCalculationAggregator {

	public SettlementRedisPipelineCalculationAggregator(StringRedisTemplate redis) {
		super(redis);
	}

	@Override
	public void append(String runKey, List<? extends SettlementCalculationForAggregation> batch) {
		byte[] hash = STRINGS.serialize(totalsKey(runKey));
		byte[] settlementIds = STRINGS.serialize(settlementIdsKey(runKey));
		redis.executePipelined((RedisCallback<Void>)connection -> {
			RedisHashCommands hashes = connection.hashCommands();
			RedisZSetCommands indexes = connection.zSetCommands();
			for (SettlementCalculationForAggregation row : batch) {
				String settlementId = row.settlementId().toString();
				String prefix = settlementId + ":";
				hashes.hIncrBy(hash, STRINGS.serialize(prefix + "gross"), minorUnits(row.gross()));
				hashes.hIncrBy(hash, STRINGS.serialize(prefix + "fee"), minorUnits(row.fee()));
				hashes.hIncrBy(hash, STRINGS.serialize(prefix + "net"), minorUnits(row.net()));
				hashes.hIncrBy(hash, STRINGS.serialize(prefix + "count"), 1L);
				indexes.zAdd(settlementIds, 0, STRINGS.serialize(settlementId));
			}
			return null;
		});
	}
}
