package jabaclass.settlement.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationRunPlan;
import jabaclass.settlement.application.dto.calculation.SettlementCalculationRunPlan.Kind;
import jabaclass.settlement.domain.repository.SettlementCalculationRunRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SettlementCalculationRunJdbcRepository implements SettlementCalculationRunRepository {

	private final NamedParameterJdbcTemplate jdbc;

	@Override
	public Optional<SettlementCalculationRunPlan> find(UUID id) {
		return jdbc.query("SELECT * FROM settlement_calculation_runs WHERE id = :id", Map.of("id", id),
			this::mapRun).stream().findFirst();
	}

	@Override
	public Optional<SettlementCalculationRunPlan> latestDaily() {
		return jdbc.query("""
			SELECT * FROM settlement_calculation_runs
			WHERE kind = 'DAILY' AND completed
			ORDER BY input_cutoff_at DESC, business_date DESC
			LIMIT 1
			""", this::mapRun).stream().findFirst();
	}

	@Override
	public boolean hasUnfinished(String month, UUID runId, boolean globalDaily) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
			SELECT EXISTS (
			    SELECT 1 FROM settlement_calculation_runs
			    WHERE NOT completed AND id <> :id
			      AND (settlement_month = :month OR (:globalDaily AND kind IN ('DAILY', 'RECALCULATE')))
			)
			""", Map.of("month", month, "id", runId, "globalDaily", globalDaily), Boolean.class));
	}

	@Override
	public boolean hasUnfinished(String month) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
			SELECT EXISTS (
			    SELECT 1 FROM settlement_calculation_runs WHERE settlement_month = :month AND NOT completed
			)
			""", Map.of("month", month), Boolean.class));
	}

	@Override
	public void insert(SettlementCalculationRunPlan plan) {
		jdbc.update("""
			INSERT INTO settlement_calculation_runs (
			    id, kind, settlement_month, business_date, input_from_at, input_cutoff_at,
			    previous_business_date, source_run_id, reason, completed
			)
			VALUES (:id, :kind, :month, :businessDate, :from, :cutoff, :previousDate, :source, :reason, false)
			""", new MapSqlParameterSource()
			.addValue("id", plan.id())
			.addValue("kind", plan.kind().name())
			.addValue("month", plan.month())
			.addValue("businessDate", plan.businessDate())
			.addValue("from", plan.inputFromAt().atOffset(ZoneOffset.UTC))
			.addValue("cutoff", plan.inputCutoffAt().atOffset(ZoneOffset.UTC))
			.addValue("previousDate", plan.previousBusinessDate())
			.addValue("source", plan.sourceRunId())
			.addValue("reason", plan.reason()));
	}

	@Override
	public void complete(UUID id) {
		jdbc.update("UPDATE settlement_calculation_runs SET completed = true WHERE id = :id", Map.of("id", id));
	}

	@Override
	public boolean hasSettlementsWithPreparationState(String month, boolean preparing) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
			SELECT EXISTS (
			    SELECT 1 FROM settlements WHERE settlement_month = :month AND (status = 'PREPARING') = :preparing
			)
			""", Map.of("month", month, "preparing", preparing), Boolean.class));
	}

	@Override
	public boolean hasOutsideRefund(UUID runId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
			SELECT EXISTS (
			    SELECT 1 FROM settlement_target_calculations refund
			    JOIN settlement_target_calculations original ON original.id = refund.original_payment_target_calculation_id
			    WHERE original.calculation_run_id = :runId
			      AND refund.calculation_run_id IS DISTINCT FROM :runId
			)
			""", Map.of("runId", runId), Boolean.class));
	}

	@Override
	public void resetResults(UUID runId) {
		jdbc.update("""
			UPDATE settlement_targets
			SET calculation_status = 'ON_HOLD', calculation_completed_at = NULL,
			    calculation_failed_reason = NULL, calculation_exception_run_id = NULL
			WHERE calculation_exception_run_id = :runId
			""", Map.of("runId", runId));
		jdbc.update("""
			DELETE FROM settlement_target_calculations WHERE calculation_run_id = :runId
			""", Map.of("runId", runId));
	}

	private SettlementCalculationRunPlan mapRun(ResultSet row, int number) throws SQLException {
		return new SettlementCalculationRunPlan(
			row.getObject("id", UUID.class),
			Kind.valueOf(row.getString("kind")),
			row.getString("settlement_month"),
			row.getObject("business_date", LocalDate.class),
			row.getObject("input_from_at", OffsetDateTime.class).toInstant(),
			row.getObject("input_cutoff_at", OffsetDateTime.class).toInstant(),
			row.getObject("previous_business_date", LocalDate.class),
			row.getObject("source_run_id", UUID.class),
			row.getString("reason"),
			row.getBoolean("completed")
		);
	}
}
