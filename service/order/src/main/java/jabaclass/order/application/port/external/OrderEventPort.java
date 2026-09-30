package jabaclass.order.application.port.external;

import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderRefund;

/** 주문 상태와 같은 트랜잭션에서 후속 업무 이벤트를 발행 예약한다. */
public interface OrderEventPort {
	void paymentCompleted(Order order);

	void orderCompleted(Order order);

	void confirmResources(Order order);

	void releaseResources(Order order);

	void refundCompleted(Order order, OrderRefund cancellation);

	void refundResources(Order order, OrderRefund cancellation);
}
