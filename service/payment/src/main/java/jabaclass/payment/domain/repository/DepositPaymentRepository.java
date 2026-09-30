package jabaclass.payment.domain.repository;

import java.util.Optional;
import java.util.UUID;

import jabaclass.payment.domain.model.DepositPayment;

public interface DepositPaymentRepository {

	DepositPayment save(DepositPayment depositPayment);

	Optional<DepositPayment> findById(UUID id);
}
