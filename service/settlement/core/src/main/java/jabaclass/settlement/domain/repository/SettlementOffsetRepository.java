package jabaclass.settlement.domain.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jabaclass.settlement.domain.model.settlement.SettlementOffset;
import jabaclass.settlement.domain.model.settlement.SettlementOffsetResult;

public interface SettlementOffsetRepository {

	List<OffsetSettlement> lockCredits(String month, List<UUID> settlementIds);

	List<OffsetSettlement> lockDebts(String beforeMonth, Set<UUID> sellerIds);

	Map<UUID, BigDecimal> appliedAmounts(List<UUID> creditIds, List<UUID> debtIds);

	void insertAll(List<SettlementOffset> offsets);

	void saveResults(List<SettlementOffsetResult> results);

	record OffsetSettlement(UUID id, UUID sellerId, BigDecimal amount) {
	}
}
