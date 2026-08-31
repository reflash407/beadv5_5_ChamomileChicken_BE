package jabaclass.settlement.infrastructure.persistence.redis;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.SettlementCalculationForAggregation;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class SettlementRedisFeeStatements {

	private static final RedisScript<Long> APPEND = RedisScript.of(
		new ClassPathResource("redis/settlement-fee-append.lua"), Long.class);
	private static final RedisScript<String> READ = RedisScript.of(
		new ClassPathResource("redis/settlement-fee-page.lua"), String.class);

	private final StringRedisTemplate redis;

	public void append(String runKey, List<? extends SettlementCalculationForAggregation> rows) {
		List<String> arguments = new ArrayList<>(rows.size() * 4);
		for (SettlementCalculationForAggregation row : rows) {
			arguments.add(row.settlementId().toString());
			arguments.add(Long.toString(SettlementFeeLine.rateMicros(row.appliedFeeRate())));
			arguments.add(Long.toString(SettlementRedisCalculationAggregator.minorUnits(row.gross())));
			arguments.add(Long.toString(SettlementRedisCalculationAggregator.minorUnits(row.fee())));
		}
		Long count = redis.execute(APPEND, List.of(key(runKey)), arguments.toArray());
		if (count == null || count != rows.size()) {
			throw mismatch();
		}
	}

	public List<SettlementAggregationTotals> attach(String runKey, List<? extends SettlementAggregationTotals> totals) {
		if (totals.isEmpty()) {
			return List.of();
		}
		Object[] ids = totals.stream().map(total -> total.settlementId().toString()).toArray();
		String response = redis.execute(READ, List.of(key(runKey)), ids);
		if (response == null || response.isEmpty()) {
			throw mismatch();
		}
		Map<UUID, List<SettlementFeeLine>> groups = new HashMap<>();
		for (String row : response.split("\n")) {
			String[] fields = row.split("\\|");
			if (fields.length != 5) {
				throw mismatch();
			}
			try {
				SettlementFeeLine line = new SettlementFeeLine(
					Long.parseLong(fields[1]), amount(fields[2]), amount(fields[3]), Long.parseLong(fields[4])
				);
				groups.computeIfAbsent(UUID.fromString(fields[0]), ignored -> new ArrayList<>()).add(line);
			} catch (IllegalArgumentException cause) {
				throw new BusinessException(SettlementErrorCode.SETTLEMENT_AGGREGATION_MISMATCH, cause);
			}
		}
		return totals.stream()
			.map(total -> total.withFeeLines(groups.getOrDefault(total.settlementId(), List.of())))
			.toList();
	}

	public void clear(String runKey) {
		redis.unlink(key(runKey));
	}

	private static BigDecimal amount(String minorUnits) {
		return BigDecimal.valueOf(Long.parseLong(minorUnits), 2);
	}

	private static String key(String runKey) {
		return "settlement:aggregation:{" + runKey + "}:fee-statements";
	}

	private static BusinessException mismatch() {
		return new BusinessException(SettlementErrorCode.SETTLEMENT_AGGREGATION_MISMATCH, "Redis 요율별 명세 누락");
	}
}
