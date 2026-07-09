package jabaclass.settlement.domain.repository;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jabaclass.settlement.domain.model.settlement.Settlement;

public interface SettlementMonthlyPreparationRepository {

	void insertPreparingSettlements(List<Settlement> settlements);

	Map<UUID, UUID> findPreparingIdsBySeller(String month, Set<UUID> sellerIds);
}
