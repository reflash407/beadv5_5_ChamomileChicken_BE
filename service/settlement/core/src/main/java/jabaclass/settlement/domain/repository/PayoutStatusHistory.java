package jabaclass.settlement.domain.repository;

import java.util.List;

import jabaclass.settlement.domain.model.payout.PayoutStatusChange;

public interface PayoutStatusHistory {

	void record(PayoutStatusChange change);

	void recordAll(List<PayoutStatusChange> changes);
}
