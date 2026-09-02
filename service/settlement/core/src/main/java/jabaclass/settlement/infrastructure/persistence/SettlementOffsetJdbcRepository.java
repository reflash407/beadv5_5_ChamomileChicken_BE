package jabaclass.settlement.infrastructure.persistence;

import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.settlement.SettlementOffset;
import jabaclass.settlement.domain.model.settlement.SettlementOffsetResult;
import jabaclass.settlement.domain.repository.SettlementOffsetRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SettlementOffsetJdbcRepository implements SettlementOffsetRepository {

	private final NamedParameterJdbcTemplate jdbc;

	@Override
	public List<OffsetSettlement> lockCredits(String month, List<UUID> settlementIds) {
		return jdbc.query("""
			SELECT credit.id, credit.seller_id, credit.settlement_amount
			FROM settlements credit
			WHERE credit.id IN (:ids) AND credit.settlement_month = :month
				AND credit.status = 'CREATED' AND credit.settlement_amount > 0
				AND NOT EXISTS (SELECT 1 FROM payout_items i WHERE i.settlement_id = credit.id)
			ORDER BY credit.seller_id
			FOR UPDATE
			""", Map.of("month", month, "ids", settlementIds), (row, number) -> new OffsetSettlement(
			row.getObject("id", UUID.class), row.getObject("seller_id", UUID.class), row.getBigDecimal("settlement_amount")));
	}

	@Override
	public List<OffsetSettlement> lockDebts(String beforeMonth, Set<UUID> sellerIds) {
		return jdbc.query("""
			SELECT debt.id, debt.seller_id, debt.settlement_amount
			FROM settlements debt
			WHERE debt.seller_id IN (:sellerIds) AND debt.settlement_month < :month
				AND debt.status = 'CREATED' AND debt.settlement_amount < 0
				AND NOT EXISTS (SELECT 1 FROM payout_items i WHERE i.settlement_id = debt.id)
			ORDER BY debt.seller_id, debt.settlement_month
			FOR UPDATE
			""", Map.of("month", beforeMonth, "sellerIds", sellerIds), (row, number) -> new OffsetSettlement(
			row.getObject("id", UUID.class), row.getObject("seller_id", UUID.class), row.getBigDecimal("settlement_amount")));
	}

	@Override
	public Map<UUID, BigDecimal> appliedAmounts(List<UUID> creditIds, List<UUID> debtIds) {
		return jdbc.query("""
			SELECT credit_settlement_id AS settlement_id, SUM(amount) AS applied
			FROM settlement_offsets WHERE credit_settlement_id IN (:creditIds)
			GROUP BY credit_settlement_id
			UNION ALL
			SELECT debt_settlement_id AS settlement_id, SUM(amount) AS applied
			FROM settlement_offsets WHERE debt_settlement_id IN (:debtIds)
			GROUP BY debt_settlement_id
			""", Map.of("creditIds", creditIds, "debtIds", debtIds),
			(row, number) -> Map.entry(row.getObject("settlement_id", UUID.class), row.getBigDecimal("applied")))
			.stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
	}

	@Override
	public void insertAll(List<SettlementOffset> offsets) {
		if (offsets.isEmpty()) {
			return;
		}
		List<Object[]> rows = offsets.stream().map(offset -> new Object[] {
			offset.getId(), offset.getDebtSettlementId(), offset.getCreditSettlementId(), offset.getAmount(),
			offset.getAppliedAt().atOffset(ZoneOffset.UTC)
		}).toList();
		jdbc.update("""
			INSERT INTO settlement_offsets (id, debt_settlement_id, credit_settlement_id, amount, applied_at)
			VALUES :rows
			""", Map.of("rows", rows));
	}

	@Override
	public void saveResults(List<SettlementOffsetResult> results) {
		if (results.isEmpty()) {
			return;
		}
		List<Object[]> rows = results.stream()
			.map(result -> new Object[] {result.getSettlementId(), result.getPayoutAmount()})
			.toList();
		jdbc.update("""
			MERGE INTO settlement_offset_results result
			USING (VALUES :rows) AS incoming(settlement_id, payout_amount)
			ON result.settlement_id = CAST(incoming.settlement_id AS uuid)
			WHEN MATCHED THEN UPDATE SET payout_amount = incoming.payout_amount
			WHEN NOT MATCHED THEN INSERT (settlement_id, payout_amount)
				VALUES (CAST(incoming.settlement_id AS uuid), incoming.payout_amount)
			""", Map.of("rows", rows));
	}
}
