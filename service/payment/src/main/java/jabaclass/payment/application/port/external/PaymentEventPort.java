package jabaclass.payment.application.port.external;

import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentCancellation;

public interface PaymentEventPort {
	void completed(Payment payment);

	void failed(Payment payment);

	void expired(Payment payment);

	void refunded(Payment payment, PaymentCancellation refund);
}
