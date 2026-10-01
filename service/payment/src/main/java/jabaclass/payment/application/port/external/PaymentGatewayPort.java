package jabaclass.payment.application.port.external;

public interface PaymentGatewayPort {
	default GatewayPaymentResult lookup(String paymentKey) {
		throw new UnsupportedOperationException("PG 조회가 필요합니다.");
	}

	void confirm(String paymentKey, String orderId, int amount);

	void refund(String paymentKey, int cancelAmount, String idempotencyKey);
}
