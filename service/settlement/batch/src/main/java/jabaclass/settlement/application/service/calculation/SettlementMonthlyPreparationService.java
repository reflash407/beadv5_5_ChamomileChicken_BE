package jabaclass.settlement.application.service.calculation;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.repository.SettlementMonthlyPreparationRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SettlementMonthlyPreparationService {

	private final SettlementMonthlyPreparationRepository repository;

	@Transactional
	public void prepare(String month, List<? extends UUID> sellerIds) {
		List<Settlement> settlements = sellerIds.stream()
			.map(sellerId -> Settlement.prepare(sellerId, month))
			.toList();
		repository.insertPreparingSettlements(settlements);
	}
}
