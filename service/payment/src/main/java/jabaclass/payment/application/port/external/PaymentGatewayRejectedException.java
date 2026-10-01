package jabaclass.payment.application.port.external;

public class PaymentGatewayRejectedException extends RuntimeException {

	public PaymentGatewayRejectedException(String message, Throwable cause) {
		super(message, cause);
	}
}
