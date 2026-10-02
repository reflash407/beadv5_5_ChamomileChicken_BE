package jabaclass.payment.domain.repository;

import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentCancellation;
import jabaclass.payment.domain.model.PaymentCancellationStatus;
import jabaclass.payment.domain.model.PaymentStatus;
import jabaclass.payment.domain.model.PaymentStatusChange.Reason;

public interface PaymentStatusHistory {

	void recordPayment(Payment payment, PaymentStatus previous, Reason reason, String evidence);

	void recordCancellation(PaymentCancellation cancellation, PaymentCancellationStatus previous, Reason reason);
}
