package jabaclass.settlement.infrastructure.persistence;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository;
import jabaclass.settlement.domain.model.payout.PayoutBatch;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class PayoutSubmissionJdbcRepository implements PayoutSubmissionRepository {

	private final NamedParameterJdbcTemplate jdbc;

	@Override
	public SubmissionBatch lockBatch(UUID batchId, UUID token, PayoutBatch.Status status) {
		return jdbc.query("""
			SELECT id, expected_payout_date
			FROM payout_batches
			WHERE id = :batchId AND lease_token = :token AND status = :status
			FOR UPDATE
			""", Map.of("batchId", batchId, "token", token, "status", status.name()), rows -> rows.next()
			? new SubmissionBatch(rows.getObject("id", UUID.class), rows.getObject("expected_payout_date", LocalDate.class))
			: null);
	}

	@Override
	public List<SubmissionItem> findItems(UUID batchId) {
		return jdbc.query("""
			SELECT id, settlement_id, ref_payout_id, toss_payout_id, destination, amount, currency, status
			FROM payout_items WHERE batch_id = :batchId ORDER BY id
			""", Map.of("batchId", batchId), (rows, index) -> new SubmissionItem(rows.getObject("id", UUID.class),
			rows.getObject("settlement_id", UUID.class), rows.getString("ref_payout_id"), rows.getString("toss_payout_id"), rows.getString("destination"),
			rows.getBigDecimal("amount"), rows.getString("currency"), PayoutItem.Status.valueOf(rows.getString("status"))));
	}

	@Override
	public void saveReceipts(List<ReceiptUpdate> receipts) {
		if (receipts.isEmpty()) {
			return;
		}
		List<Object[]> rows = receipts.stream().map(receipt -> new Object[] {
			receipt.itemId(),
			receipt.status().name(),
			receipt.providerId(),
			receipt.providerStatus(),
			receipt.payoutDate(),
			receipt.errorCode(),
			receipt.checkAt().atOffset(ZoneOffset.UTC)
		}).toList();
		try {
			jdbc.update("""
				UPDATE payout_items item
				SET status = receipt.status, toss_payout_id = receipt.provider_id, provider_status = receipt.provider_status,
					provider_payout_date = CAST(receipt.payout_date AS date), last_error_code = receipt.error_code,
					next_check_at = CAST(receipt.check_at AS timestamp with time zone), finalized_at = NULL
				FROM (VALUES :rows) AS receipt(id, status, provider_id, provider_status, payout_date, error_code, check_at)
				WHERE item.id = CAST(receipt.id AS uuid)
				""", Map.of("rows", rows));
		} catch (DuplicateKeyException exception) {
			throw new ProviderIdConflict(exception);
		}
	}

	@Override
	public void deferChecks(Map<Instant, List<UUID>> itemIdsByCheckAt) {
		itemIdsByCheckAt.forEach((checkAt, itemIds) -> jdbc.update("""
			UPDATE payout_items SET next_check_at = :checkAt WHERE id IN (:itemIds)
			""", Map.of("checkAt", checkAt.atOffset(ZoneOffset.UTC), "itemIds", itemIds)));
	}

	@Override
	public List<LinkedSettlement> lockLinkedSettlements(List<UUID> itemIds) {
		return jdbc.query("""
			SELECT id, status, transfer_operation_id, transferred_at
			FROM settlements
			WHERE id IN (
				SELECT settlement_id FROM payout_items WHERE id IN (:itemIds)
			)
			ORDER BY id FOR UPDATE
			""", Map.of("itemIds", itemIds), (rows, index) -> new LinkedSettlement(rows.getObject("id", UUID.class),
			rows.getObject("transfer_operation_id", UUID.class), SettlementStatus.valueOf(rows.getString("status")), rows.getObject("transferred_at", LocalDateTime.class)));
	}

	@Override
	public void closeItems(List<UUID> itemIds, PayoutItem.Status status, String code, Instant finalizedAt) {
		if (itemIds.isEmpty()) {
			return;
		}
		jdbc.update("""
			UPDATE payout_items
			SET status = :status, last_error_code = :code, finalized_at = :finalizedAt, active_settlement_id = NULL
			WHERE id IN (:itemIds)
			""", new MapSqlParameterSource("itemIds", itemIds).addValue("status", status.name())
			.addValue("code", code).addValue("finalizedAt", finalizedAt.atOffset(ZoneOffset.UTC)));
	}

	@Override
	public void updateSettlements(List<SettlementUpdate> updates, Instant now) {
		if (updates.isEmpty()) {
			return;
		}
		List<Object[]> rows = updates.stream().map(update -> new Object[] {
			update.id(), update.status().name(), update.operationId(), update.transferredAt()
		}).toList();
		jdbc.update("""
			UPDATE settlements s
			SET status = changes.status, transfer_operation_id = CAST(changes.operation_id AS uuid),
				transferred_at = CAST(changes.transferred_at AS timestamp), updated_at = :now
			FROM (VALUES :rows) AS changes(id, status, operation_id, transferred_at)
			WHERE s.id = CAST(changes.id AS uuid)
			""", Map.of("rows", rows, "now", LocalDateTime.ofInstant(now, ZoneOffset.UTC)));
	}

	@Override
	public void resolve(UUID batchId, PayoutBatch.Status status, String code, Instant checkAt) {
		jdbc.update("""
			UPDATE payout_batches
			SET status = :status, last_error_code = :code, next_retry_at = :checkAt, lease_token = NULL, lease_until = NULL
			WHERE id = :batchId
			""", new MapSqlParameterSource("batchId", batchId).addValue("status", status.name())
			.addValue("code", code).addValue("checkAt", checkAt == null ? null : checkAt.atOffset(ZoneOffset.UTC)));
	}

	@Override
	public Map<String, UUID> findProviderIdOwners(List<String> providerIds) {
		return jdbc.query("""
			SELECT toss_payout_id, id FROM payout_items WHERE toss_payout_id IN (:providerIds)
			""", Map.of("providerIds", providerIds), rows -> {
			Map<String, UUID> owners = new HashMap<>();
			while (rows.next()) {
				owners.put(rows.getString("toss_payout_id"), rows.getObject("id", UUID.class));
			}
			return owners;
		});
	}

	@Override
	public void recordFinding(String id, String kind, String reference, String providerId, LocalDate date, Instant now) {
		MapSqlParameterSource parameters = new MapSqlParameterSource("id", id).addValue("kind", kind)
			.addValue("reference", reference).addValue("providerId", providerId).addValue("date", date)
			.addValue("now", now.atOffset(ZoneOffset.UTC));
		if (jdbc.update("""
			UPDATE payout_reconciliation_findings SET detected_at = :now, resolved_at = NULL WHERE id = :id
			""", parameters) == 0) {
			jdbc.update("""
				INSERT INTO payout_reconciliation_findings (
					id, kind, ref_payout_id, toss_payout_id, payout_date_from, payout_date_to, detected_at
				) VALUES (:id, :kind, :reference, :providerId, :date, :date, :now)
				""", parameters);
		}
	}

}
