package jabaclass.settlement.infrastructure.persistence;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.SettlementMonthlyPreparationRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SettlementMonthlyPreparationJdbcRepository implements SettlementMonthlyPreparationRepository {

	private final NamedParameterJdbcTemplate jdbc;

	@Override
	public void insertPreparingSettlements(List<Settlement> settlements) {
		if (settlements.isEmpty()) {
			return;
		}

		LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
		SqlParameterSource[] parameters = settlements.stream()
			.map(settlement -> new MapSqlParameterSource()
				.addValue("id", settlement.getId())
				.addValue("sellerId", settlement.getSellerId())
				.addValue("month", settlement.getSettlementMonth())
				.addValue("original", settlement.getOriginalAmount())
				.addValue("fee", settlement.getFeeAmount())
				.addValue("feeRate", settlement.getFeeRate())
				.addValue("net", settlement.getSettlementAmount())
				.addValue("calculationCount", settlement.getCalculationCount())
				.addValue("status", settlement.getStatus().name())
				.addValue("now", now))
			.toArray(SqlParameterSource[]::new);

		jdbc.batchUpdate("""
			INSERT INTO settlements (
			    id, seller_id, settlement_month, original_amount, fee_amount, fee_rate,
			    settlement_amount, calculation_count, status, created_at, updated_at
			)
			VALUES (:id, :sellerId, :month, :original, :fee, :feeRate, :net, :calculationCount, :status, :now, :now)
			""", parameters);
	}

	@Override
	public Map<UUID, UUID> findPreparingIdsBySeller(String month, Set<UUID> sellerIds) {
		if (sellerIds.isEmpty()) {
			return Map.of();
		}

		Map<UUID, UUID> idsBySeller = new HashMap<>();
		jdbc.query("""
			SELECT seller_id, id
			FROM settlements
			WHERE settlement_month = :month AND seller_id IN (:sellerIds) AND status = :status
			""", Map.of("month", month, "sellerIds", sellerIds, "status", SettlementStatus.PREPARING.name()), resultSet -> {
			idsBySeller.put(resultSet.getObject("seller_id", UUID.class), resultSet.getObject("id", UUID.class));
		});
		return idsBySeller;
	}
}
