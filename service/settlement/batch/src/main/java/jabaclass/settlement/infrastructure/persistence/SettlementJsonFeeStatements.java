package jabaclass.settlement.infrastructure.persistence;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;

@Repository
class SettlementJsonFeeStatements {

	private static final TypeReference<List<SettlementFeeLine>> DOCUMENT_TYPE = new TypeReference<>() {
	};

	private final NamedParameterJdbcTemplate jdbc;
	private final ObjectMapper mapper;
	private final String updateSql;

	SettlementJsonFeeStatements(
		NamedParameterJdbcTemplate jdbc, ObjectMapper mapper, SettlementAggregationBulkUpdater updater
	) {
		this.jdbc = jdbc;
		this.mapper = mapper;
		this.updateSql = """
			UPDATE settlements
			SET fee_statement_lines = %s
			WHERE id = :id AND fee_statement_lines IS NOT NULL
			""".formatted(updater.jsonValue(":document"));
	}

	String encode(Collection<SettlementFeeLine> lines) {
		try {
			return mapper.writeValueAsString(lines);
		} catch (JsonProcessingException exception) {
			throw new DataIntegrityViolationException("정산 수수료 명세 JSON 직렬화에 실패했습니다.", exception);
		}
	}

	void addFromCalculations(List<UUID> calculationIds) {
		Map<UUID, Map<Long, SettlementFeeLine>> statements = jdbc.query("""
			WITH delta AS (
				SELECT settlement_id, coalesce(cast(applied_fee_rate * 1000000 as bigint), -1) AS rate_micros,
					sum(settlement_base_amount) AS base_amount, sum(fee_amount) AS fee_amount,
					count(*) AS transaction_count
				FROM settlement_target_calculations
				WHERE id IN (:ids)
				GROUP BY settlement_id, applied_fee_rate
			)
			SELECT delta.*, s.fee_statement_lines
			FROM delta JOIN settlements s ON s.id = delta.settlement_id
			WHERE s.fee_statement_lines IS NOT NULL
			ORDER BY delta.settlement_id, delta.rate_micros
			""", Map.of("ids", calculationIds), rows -> {
				Map<UUID, Map<Long, SettlementFeeLine>> result = new LinkedHashMap<>();
				while (rows.next()) {
					UUID id = rows.getObject("settlement_id", UUID.class);
					String document = rows.getString("fee_statement_lines");
					Map<Long, SettlementFeeLine> lines = result.computeIfAbsent(id, key -> decode(document));
					SettlementFeeLine delta = new SettlementFeeLine(
						rows.getLong("rate_micros"), rows.getBigDecimal("base_amount"),
						rows.getBigDecimal("fee_amount"), rows.getLong("transaction_count")
					);
					lines.merge(delta.rateMicros(), delta, SettlementJsonFeeStatements::add);
				}
				return result;
			});
		for (Map.Entry<UUID, Map<Long, SettlementFeeLine>> entry : statements.entrySet()) {
			int updated = jdbc.update(updateSql, Map.of("id", entry.getKey(), "document", encode(entry.getValue().values())));
			if (updated != 1) {
				throw new DataIntegrityViolationException("수수료 명세 보정 중 정산이 변경됐습니다. settlementId=" + entry.getKey());
			}
		}
	}

	private Map<Long, SettlementFeeLine> decode(String document) {
		try {
			Map<Long, SettlementFeeLine> lines = new TreeMap<>();
			for (SettlementFeeLine line : mapper.readValue(document, DOCUMENT_TYPE)) {
				if (lines.putIfAbsent(line.rateMicros(), line) != null) {
					throw new DataIntegrityViolationException("정산 수수료 명세에 중복된 요율이 있습니다.");
				}
			}
			return lines;
		} catch (JsonProcessingException exception) {
			throw new DataIntegrityViolationException("정산 수수료 명세 JSON 역직렬화에 실패했습니다.", exception);
		}
	}

	private static SettlementFeeLine add(SettlementFeeLine existing, SettlementFeeLine delta) {
		return new SettlementFeeLine(
			existing.rateMicros(), existing.base().add(delta.base()), existing.fee().add(delta.fee()),
			Math.addExact(existing.count(), delta.count())
		);
	}
}
