package jabaclass.settlement.application.service.payout;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;

import jabaclass.settlement.domain.model.payout.PayoutObservation;
import jabaclass.settlement.application.port.external.PayoutPort;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PayoutAuditService {

	private final PayoutPages pages;
	private final PayoutAuditComparison comparison;
	private final PayoutPort provider;

	public void audit(String month) {
		provider.requireConfigured();
		YearMonth dates = YearMonth.parse(month);
		for (int day = 1; day <= dates.lengthOfMonth(); day++) {
			LocalDate date = dates.atDay(day);
			List<PayoutObservation> completeDay = new ArrayList<>();
			pages.readAll(date, date, page -> completeDay.addAll(page.items()));
			comparison.compare(date, provider.scope(), completeDay);
		}
	}
}
