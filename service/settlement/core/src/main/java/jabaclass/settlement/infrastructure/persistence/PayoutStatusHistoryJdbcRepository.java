package jabaclass.settlement.infrastructure.persistence;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.domain.model.payout.PayoutStatusChange;
import jabaclass.settlement.domain.repository.PayoutStatusHistory;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class PayoutStatusHistoryJdbcRepository implements PayoutStatusHistory {

	private final NamedParameterJdbcTemplate jdbc;

	@Override
	public void record(PayoutStatusChange change) {
		recordAll(List.of(change));
	}

	@Override
	public void recordAll(List<PayoutStatusChange> changes) {
		List<Object[]> rows = changes.stream()
			.filter(change -> change.getPreviousStatus() != change.getNextStatus())
			.map(change -> new Object[] {
				change.getPayoutItemId(),
				change.getPreviousStatus() == null ? null : change.getPreviousStatus().name(),
				change.getNextStatus().name(),
				change.getSource().name(),
				change.getEvidence(),
				change.getEventId(),
				change.getChangedAt().atOffset(ZoneOffset.UTC)
			})
			.toList();
		if (rows.isEmpty()) {
			return;
		}

		jdbc.update("""
			INSERT INTO payout_status_history (
				payout_item_id, previous_status, next_status, source, evidence, event_id, changed_at
			) VALUES :rows
			""", Map.of("rows", rows));
	}
}
