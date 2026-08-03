package jabaclass.payment.common.error;

public class PaymentException extends BusinessException {

	public PaymentException(PaymentErrorCode errorCode) {
		super(errorCode);
	}

	public PaymentException(PaymentErrorCode errorCode, Throwable cause) {
		super(errorCode, cause);
	}
}
