package jabaclass.settlement.application.service.payout;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.domain.model.settlement.SettlementOffset;
import jabaclass.settlement.domain.model.settlement.SettlementOffsetResult;
import jabaclass.settlement.domain.repository.SettlementOffsetRepository;
import jabaclass.settlement.domain.repository.SettlementOffsetRepository.OffsetSettlement;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SettlementOffsetService {

	private final SettlementOffsetRepository offsets;

	@Transactional
	public void apply(String month, List<UUID> settlementIds) {
		if (settlementIds.isEmpty()) {
			return;
		}
		List<OffsetSettlement> credits = offsets.lockCredits(month, settlementIds);
		if (credits.isEmpty()) {
			return;
		}
		Set<UUID> sellers = credits.stream().map(OffsetSettlement::sellerId).collect(Collectors.toSet());
		List<OffsetSettlement> debts = offsets.lockDebts(month, sellers);
		if (debts.isEmpty()) {
			return;
		}

		Map<UUID, BigDecimal> applied = offsets.appliedAmounts(
			credits.stream().map(OffsetSettlement::id).toList(), debts.stream().map(OffsetSettlement::id).toList());
		Map<UUID, List<OffsetSettlement>> debtsBySeller = debts.stream()
			.collect(Collectors.groupingBy(OffsetSettlement::sellerId));
		Instant appliedAt = Instant.now();
		List<SettlementOffset> allocated = new ArrayList<>();
		List<SettlementOffsetResult> results = new ArrayList<>();
		for (OffsetSettlement credit : credits) {
			BigDecimal before = credit.amount().subtract(applied.getOrDefault(credit.id(), BigDecimal.ZERO));
			BigDecimal after = allocate(
				credit.id(), before, debtsBySeller.getOrDefault(credit.sellerId(), List.of()), applied, appliedAt, allocated);
			if (after.compareTo(before) < 0) {
				results.add(new SettlementOffsetResult(credit.id(), after));
			}
		}
		offsets.insertAll(allocated);
		offsets.saveResults(results);
	}

	private BigDecimal allocate(
		UUID creditId, BigDecimal available, List<OffsetSettlement> debts, Map<UUID, BigDecimal> applied,
		Instant appliedAt, List<SettlementOffset> allocated
	) {
		for (OffsetSettlement debt : debts) {
			if (available.signum() <= 0) {
				break;
			}
			BigDecimal outstanding = debt.amount().negate().subtract(applied.getOrDefault(debt.id(), BigDecimal.ZERO));
			if (outstanding.signum() > 0) {
				BigDecimal amount = available.min(outstanding);
				allocated.add(new SettlementOffset(debt.id(), creditId, amount, appliedAt));
				available = available.subtract(amount);
			}
		}
		return available;
	}
}
