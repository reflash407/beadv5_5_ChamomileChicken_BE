package jabaclass.settlement.infrastructure.persistence;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.SettlementAdjustmentRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SettlementAdjustmentJdbcRepository implements SettlementAdjustmentRepository {

	private final NamedParameterJdbcTemplate jdbc;

	@Override
	public boolean hasUnavailableCandidates(String month, LocalDateTime from, LocalDateTime until, LocalDateTime occurredUntil) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
			SELECT EXISTS (
			    SELECT 1 FROM settlement_targets t
			    JOIN settlements s ON s.seller_id = t.seller_id AND s.settlement_month = t.settlement_month
			    WHERE t.settlement_month = :month AND t.created_at >= :from AND t.created_at < :until
			      AND t.occurred_at < :occurredUntil AND t.calculation_status <> 'INVALID'
			      AND NOT EXISTS (SELECT 1 FROM settlement_target_calculations c WHERE c.settlement_target_id = t.id)
			      AND (
			          s.status <> 'CREATED' OR s.transferred_at IS NOT NULL OR s.transfer_operation_id IS NOT NULL
			          OR EXISTS (SELECT 1 FROM payout_items i WHERE i.settlement_id = s.id)
			          OR EXISTS (SELECT 1 FROM settlement_offset_results r WHERE r.settlement_id = s.id)
			          OR EXISTS (SELECT 1 FROM settlement_offsets o
			              WHERE o.credit_settlement_id = s.id OR o.debt_settlement_id = s.id)
			      )
			)
			""", Map.of("month", month, "from", from, "until", until, "occurredUntil", occurredUntil), Boolean.class));
	}

	@Override
	public List<Balance> lockBalances(String month, Set<UUID> sellerIds) {
		return jdbc.query("""
			SELECT id, seller_id, status, original_amount, fee_amount, settlement_amount, calculation_count,
			       transferred_at, transfer_operation_id
			FROM settlements
			WHERE settlement_month = :month AND seller_id IN (:sellerIds)
			ORDER BY id
			FOR UPDATE
			""", Map.of("month", month, "sellerIds", sellerIds), (row, number) -> new Balance(
			row.getObject("seller_id", UUID.class),
			new SettlementAggregationTotals(
				row.getObject("id", UUID.class),
				row.getBigDecimal("original_amount"),
				row.getBigDecimal("fee_amount"),
				row.getBigDecimal("settlement_amount"),
				row.getLong("calculation_count")),
			SettlementStatus.valueOf(row.getString("status")),
			row.getObject("transferred_at") != null || row.getObject("transfer_operation_id") != null
		));
	}

	@Override
	public boolean hasPayoutOrOffset(Set<UUID> ids) {
		if (ids.isEmpty()) {
			return false;
		}
		return Boolean.TRUE.equals(jdbc.queryForObject("""
			SELECT EXISTS (SELECT 1 FROM payout_items WHERE settlement_id IN (:ids))
			    OR EXISTS (SELECT 1 FROM settlement_offset_results WHERE settlement_id IN (:ids))
			    OR EXISTS (
			        SELECT 1 FROM settlement_offsets
			        WHERE credit_settlement_id IN (:ids) OR debt_settlement_id IN (:ids)
			    )
			""", Map.of("ids", ids), Boolean.class));
	}

	@Override
	public void appendHistory(UUID runId, List<Change> changes) {
		LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
		SqlParameterSource[] parameters = changes.stream()
			.map(change -> new MapSqlParameterSource()
				.addValue("id", UUID.randomUUID())
				.addValue("settlementId", change.after().settlementId())
				.addValue("runId", runId)
				.addValue("newSettlement", change.newSettlement())
				.addValue("previous", change.before().net())
				.addValue("adjusted", change.after().net())
				.addValue("grossDelta", change.after().gross().subtract(change.before().gross()))
				.addValue("feeDelta", change.after().fee().subtract(change.before().fee()))
				.addValue("countDelta", change.after().count() - change.before().count())
				.addValue("now", now))
			.toArray(SqlParameterSource[]::new);

		jdbc.batchUpdate("""
			INSERT INTO settlement_adjustment_history (
			    id, settlement_id, run_id, new_settlement, previous_amount, adjusted_amount,
			    gross_delta, fee_delta, calculation_count_delta, created_at, updated_at
			)
			VALUES (
			    :id, :settlementId, :runId, :newSettlement, :previous, :adjusted,
			    :grossDelta, :feeDelta, :countDelta, :now, :now
			)
			""", parameters);
	}
}
