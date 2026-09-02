package jabaclass.settlement.infrastructure.persistence;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.payout.PayoutBatch;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.PayoutPreparationRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class PayoutPreparationJdbcRepository implements PayoutPreparationRepository {

	private final NamedParameterJdbcTemplate jdbc;

	@Override
	public UUID nextPreparedBatchId(String month, UUID afterId, Instant now) {
		MapSqlParameterSource parameters = new MapSqlParameterSource("month", month)
			.addValue("afterId", afterId)
			.addValue("now", now.atOffset(ZoneOffset.UTC));
		return jdbc.query("""
			SELECT id
			FROM payout_batches
			WHERE settlement_month = :month AND status = 'PREPARED'
				AND (next_retry_at IS NULL OR next_retry_at <= :now)
				AND (CAST(:afterId AS uuid) IS NULL OR id > CAST(:afterId AS uuid))
			ORDER BY id
			LIMIT 1
			""", parameters, rows -> rows.next() ? rows.getObject("id", UUID.class) : null);
	}

	@Override
	public List<Candidate> lockCandidates(String month, List<UUID> settlementIds) {
		return jdbc.query("""
			SELECT s.id, d.destination, COALESCE((
				SELECT o.payout_amount FROM settlement_offset_results o WHERE o.settlement_id = s.id
			), s.settlement_amount) AS payout_amount
			FROM settlements s
			JOIN settlement_payout_destinations d ON d.seller_id = s.seller_id AND d.enabled
			WHERE s.id IN (:ids) AND s.settlement_month = :month AND s.status = 'CREATED'
				AND NOT EXISTS (
					SELECT 1 FROM settlements earlier
					WHERE earlier.seller_id = s.seller_id AND earlier.settlement_month < :month
						AND earlier.status IN ('PENDING', 'UNKNOWN', 'NEEDS_REVIEW')
				)
			ORDER BY s.seller_id
			FOR UPDATE SKIP LOCKED
			""", Map.of("month", month, "ids", settlementIds),
			(row, number) -> new Candidate(row.getObject("id", UUID.class), row.getBigDecimal("payout_amount"),
				row.getString("destination")));
	}

	@Override
	public Map<UUID, LatestAttempt> latestAttempts(List<UUID> settlementIds) {
		return jdbc.query("""
			SELECT i.settlement_id, i.id, i.attempt_no, i.amount, i.retry_approved,
				i.status AS item_status, b.status AS batch_status
			FROM payout_items i
			JOIN payout_batches b ON b.id = i.batch_id
			WHERE i.settlement_id IN (:ids) AND NOT EXISTS (
				SELECT 1 FROM payout_items later WHERE later.settlement_id = i.settlement_id AND later.attempt_no > i.attempt_no
			)
			""", Map.of("ids", settlementIds), (row, number) -> Map.entry(row.getObject("settlement_id", UUID.class),
			new LatestAttempt(row.getObject("id", UUID.class), row.getInt("attempt_no"),
				row.getBigDecimal("amount"), row.getBoolean("retry_approved"),
				PayoutItem.Status.valueOf(row.getString("item_status")),
				PayoutBatch.Status.valueOf(row.getString("batch_status")))))
			.stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
	}

	@Override
	public void savePrepared(PayoutBatch batch, List<PayoutItem> items) {
		jdbc.update("""
			INSERT INTO payout_batches (
				id, idempotency_key, request_payload, settlement_month, expected_payout_date, provider_scope, status, attempt_count
			) VALUES (:id, :idempotencyKey, :payload, :month, :date, :scope, :status, :attemptCount)
			""", Map.of("id", batch.getId(), "idempotencyKey", batch.getIdempotencyKey(),
				"payload", batch.getRequestPayload(), "month", batch.getSettlementMonth(), "date", batch.getExpectedPayoutDate(),
				"scope", batch.getProviderScope(), "status", batch.getStatus().name(), "attemptCount", batch.getAttemptCount()));

		List<Object[]> itemRows = items.stream().map(item -> new Object[] {
			item.getId(), item.getBatchId(), item.getSettlementId(), item.getActiveSettlementId(), item.getAttemptNo(),
			item.getRetryOfItemId(), item.getRefPayoutId(), item.getDestination(), item.getAmount(), item.getCurrency(),
			item.getExpectedPayoutDate(), item.getStatus().name(), item.isRetryApproved()
		}).toList();
		jdbc.update("""
			INSERT INTO payout_items (
				id, batch_id, settlement_id, active_settlement_id, attempt_no, retry_of_item_id,
				ref_payout_id, destination, amount, currency, expected_payout_date, status, retry_approved
			) VALUES :rows
			""", Map.of("rows", itemRows));
	}

	@Override
	public int consumeRetryApprovals(List<UUID> itemIds) {
		if (itemIds.isEmpty()) {
			return 0;
		}
		return jdbc.update("""
			UPDATE payout_items SET retry_approved = FALSE WHERE id IN (:ids) AND retry_approved = TRUE
			""", Map.of("ids", itemIds));
	}

	@Override
	public int updateSettlements(List<SettlementAssignment> assignments, SettlementStatus expected,
		SettlementStatus next, LocalDateTime now
	) {
		List<Object[]> rows = assignments.stream()
			.map(change -> new Object[] {change.settlementId(), change.payoutItemId()}).toList();
		return jdbc.update("""
			UPDATE settlements s
			SET status = :status, transfer_operation_id = CAST(prepared.payout_item_id AS uuid), updated_at = :now
			FROM (VALUES :rows) AS prepared(settlement_id, payout_item_id)
			WHERE s.id = CAST(prepared.settlement_id AS uuid) AND s.status = :expected
			""", Map.of("rows", rows, "status", next.name(), "expected", expected.name(), "now", now));
	}
}
