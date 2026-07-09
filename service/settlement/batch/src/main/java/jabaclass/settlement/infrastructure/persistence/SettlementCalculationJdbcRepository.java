package jabaclass.settlement.infrastructure.persistence;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.application.dto.calculation.SettlementTargetUpdate;
import jabaclass.settlement.domain.model.LegacySettlementCalculationLink;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculationStatus;
import jabaclass.settlement.domain.repository.SettlementCalculationRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SettlementCalculationJdbcRepository implements SettlementCalculationRepository {

	private static final int MAX_WRITE_ROWS = 1_000;
	private static final int MAX_HOLD_REASON_LENGTH = 500;

	private final NamedParameterJdbcTemplate jdbcTemplate;

	@Override
	public void linkLegacyCalculations(List<? extends LegacySettlementCalculationLink> links) {
		LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
		SqlParameterSource[] parameters = links.stream()
			.map(link -> new MapSqlParameterSource()
				.addValue("id", link.calculationId())
				.addValue("settlementId", link.settlementId())
				.addValue("now", now))
			.toArray(SqlParameterSource[]::new);

		jdbcTemplate.batchUpdate("""
			UPDATE settlement_target_calculations
			SET settlement_id = :settlementId, aggregated_at = :now, updated_at = :now
			WHERE id = :id AND settlement_id IS NULL
			""", parameters);
	}

	@Override
	public void insertCalculations(List<SettlementTargetCalculation> calculations) {
		insertCalculations(calculations, null);
	}

	@Override
	public void insertCalculations(List<SettlementTargetCalculation> calculations, UUID runId) {
		insertRows(
			"""
				INSERT INTO settlement_target_calculations (
					id,
					settlement_target_id,
					settlement_month,
					seller_id,
					settlement_base_amount,
					seller_grade_id,
					grade_policy_id,
					base_fee_rate,
					applied_promotion_id,
					applied_promotion_type,
					promotion_discount_rate,
					applied_fee_rate,
					original_payment_target_calculation_id,
					calculation_run_id,
					fee_amount,
					net_amount,
					settlement_id,
					aggregated_at,
					calculated_at,
					created_at,
					updated_at
				)
				VALUES :rows
				""",
			calculations,
			calculation -> new Object[] {
				calculation.getId(),
				calculation.getSettlementTargetId(),
				calculation.getSettlementMonth(),
				calculation.getSellerId(),
				calculation.getSettlementBaseAmount(),
				calculation.getSellerGradeId(),
				calculation.getGradePolicyId(),
				calculation.getBaseFeeRate(),
				calculation.getAppliedPromotionId(),
				calculation.getAppliedPromotionType(),
				calculation.getPromotionDiscountRate(),
				calculation.getAppliedFeeRate(),
				calculation.getOriginalPaymentTargetCalculationId(),
				runId,
				calculation.getFeeAmount(),
				calculation.getNetAmount(),
				calculation.getSettlementId(),
				calculation.getAggregatedAt(),
				calculation.getCalculatedAt(),
				calculation.getCalculatedAt(),
				calculation.getCalculatedAt()
			}
		);
	}

	@Override
	public void updateTargets(List<SettlementTargetUpdate> updates) {
		updateTargets(updates, null);
	}

	@Override
	public void updateTargets(List<SettlementTargetUpdate> updates, UUID runId) {
		Map<SettlementTargetCalculationStatus, Map<String, List<UUID>>> targetsByStatus =
			new EnumMap<>(SettlementTargetCalculationStatus.class);

		for (SettlementTargetUpdate update : updates) {
			String reason = update.reason();
			if (reason != null && reason.length() > MAX_HOLD_REASON_LENGTH) {
				reason = reason.substring(0, MAX_HOLD_REASON_LENGTH);
			}

			targetsByStatus.computeIfAbsent(update.status(), status -> new HashMap<>())
				.computeIfAbsent(reason, key -> new ArrayList<>())
				.add(update.id());
		}

		LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
		targetsByStatus.forEach((status, targetsByReason) ->
			targetsByReason.forEach((reason, ids) -> updateTargetGroup(
				ids,
				status,
				reason,
				now,
				runId
			))
		);
	}

	private void updateTargetGroup(
		List<UUID> ids,
		SettlementTargetCalculationStatus status,
		String reason,
		LocalDateTime now,
		UUID runId
	) {
		LocalDateTime completedAt = status == SettlementTargetCalculationStatus.CALCULATED ? now : null;

		for (int offset = 0; offset < ids.size(); offset += MAX_WRITE_ROWS) {
			List<UUID> group = ids.subList(offset, Math.min(offset + MAX_WRITE_ROWS, ids.size()));
			MapSqlParameterSource parameters = new MapSqlParameterSource("ids", group)
				.addValue("status", status.name())
				.addValue("reason", reason)
				.addValue("completedAt", completedAt)
				.addValue("runId", runId)
				.addValue("now", now);

			int affected = jdbcTemplate.update(
				"""
					UPDATE settlement_targets
					SET calculation_status = :status,
					    calculation_failed_reason = :reason,
					    calculation_completed_at = :completedAt,
					    calculation_exception_run_id = :runId,
					    updated_at = :now
					WHERE id IN (:ids)
					""",
				parameters
			);
			requireAffectedRows(affected, group.size());
		}
	}

	private <T> void insertRows(String sql, List<T> rows, Function<T, Object[]> toValues) {
		for (int offset = 0; offset < rows.size(); offset += MAX_WRITE_ROWS) {
			List<Object[]> values = rows.subList(offset, Math.min(offset + MAX_WRITE_ROWS, rows.size()))
				.stream()
				.map(toValues)
				.toList();

			int affected = jdbcTemplate.update(sql, new MapSqlParameterSource("rows", values));
			requireAffectedRows(affected, values.size());
		}
	}

	private void requireAffectedRows(int affected, int expected) {
		if (affected != expected) {
			throw new DataIntegrityViolationException("정산 쓰기 영향 행 수 불일치. expected=" + expected + ", affected=" + affected);
		}
	}
}
