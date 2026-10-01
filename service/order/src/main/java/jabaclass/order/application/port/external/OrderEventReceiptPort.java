package jabaclass.order.application.port.external;

import java.util.UUID;

/** 이벤트 처리 사실은 주문 상태 전이와 함께 저장한다. */
public interface OrderEventReceiptPort {
	boolean isProcessed(UUID eventId);

	void markProcessed(UUID eventId);
}
