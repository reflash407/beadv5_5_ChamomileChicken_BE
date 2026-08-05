package jabaclass.settlement.infrastructure.persistence;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;

@Repository
class SettlementAggregationBulkUpdater {

	private static final int MAX_UPDATE_ROWS = 1_000;
	private static final String UPDATE_SQL = """
		UPDATE settlements
		SET original_amount = CAST(totals.gross AS numeric(19, 2)),
		    fee_amount = CAST(totals.fee AS numeric(19, 2)),
		    fee_rate = CAST(totals.fee_rate AS numeric(10, 6)),
		    settlement_amount = CAST(totals.net AS numeric(19, 2)),
		    calculation_count = CAST(totals.calculation_count AS bigint),
		    status = :nextStatus,
		    updated_at = :now%s
		FROM (VALUES :rows) AS totals(id, gross, fee, fee_rate, net, calculation_count%s)
		WHERE settlements.id = CAST(totals.id AS uuid)
		  AND settlements.settlement_month = :month
		  AND settlements.status = :expectedStatus
		""";

	private final NamedParameterJdbcTemplate jdbc;
	private final boolean h2;
	private final String amountUpdateSql;
	private final String feeDocumentUpdateSql;

	SettlementAggregationBulkUpdater(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
		String databaseName = jdbc.getJdbcTemplate().execute(
			(ConnectionCallback<String>) connection -> connection.getMetaData().getDatabaseProductName()
		);
		this.h2 = "H2".equals(databaseName);
		this.amountUpdateSql = returning(UPDATE_SQL.formatted("", ""));
		this.feeDocumentUpdateSql = returning(UPDATE_SQL.formatted(
			", fee_statement_lines = " + jsonValue("totals.fee_lines"), ", fee_lines"
		));
	}

	List<SettlementAggregationTotals> update(
		String month, List<? extends SettlementAggregationTotals> totals, SettlementStatus expected, SettlementStatus next
	) {
		return update(month, totals, expected, next, amountUpdateSql, SettlementAggregationBulkUpdater::amounts);
	}

	int updateWithFeeDocuments(
		String month, List<? extends SettlementAggregationTotals> totals, SettlementStatus expected,
		SettlementStatus next, Function<SettlementAggregationTotals, String> feeDocument
	) {
		return update(month, totals, expected, next, feeDocumentUpdateSql, total -> {
			Object[] amounts = amounts(total);
			Object[] values = Arrays.copyOf(amounts, amounts.length + 1);
			values[amounts.length] = feeDocument.apply(total);
			return values;
		}).size();
	}

	String jsonValue(String expression) {
		return h2 ? expression + " FORMAT JSON" : "CAST(" + expression + " AS jsonb)";
	}

	private String returning(String statement) {
		return h2 ? "SELECT id FROM FINAL TABLE (\n" + statement + ")" : statement + "RETURNING settlements.id";
	}

	private List<SettlementAggregationTotals> update(
		String month, List<? extends SettlementAggregationTotals> totals, SettlementStatus expected,
		SettlementStatus next, String sql, Function<SettlementAggregationTotals, Object[]> rowValues
	) {
		if (totals.isEmpty()) {
			return List.of();
		}

		Map<UUID, SettlementAggregationTotals> byId = new LinkedHashMap<>();
		for (SettlementAggregationTotals total : totals) {
			byId.putIfAbsent(total.settlementId(), total);
		}
		List<SettlementAggregationTotals> candidates = new ArrayList<>(byId.values());
		LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
		List<SettlementAggregationTotals> updated = new ArrayList<>();
		for (int offset = 0; offset < candidates.size(); offset += MAX_UPDATE_ROWS) {
			List<SettlementAggregationTotals> group = candidates.subList(
				offset, Math.min(offset + MAX_UPDATE_ROWS, candidates.size())
			);
			MapSqlParameterSource parameters = new MapSqlParameterSource("rows", group.stream().map(rowValues).toList())
				.addValue("month", month)
				.addValue("expectedStatus", expected.name())
				.addValue("nextStatus", next.name())
				.addValue("now", now);
			Set<UUID> updatedIds = new HashSet<>(jdbc.query(
				sql, parameters, (row, index) -> row.getObject("id", UUID.class)
			));
			for (SettlementAggregationTotals total : group) {
				if (updatedIds.contains(total.settlementId())) {
					updated.add(total);
				}
			}
		}
		return updated;
	}

	private static Object[] amounts(SettlementAggregationTotals total) {
		return new Object[] {
			total.settlementId(), total.gross(), total.fee(), total.effectiveRate(), total.net(), total.count()
		};
	}
}
