package jabaclass.order.application.exception;

import jabaclass.order.common.error.BusinessException;

/** 주문 준비를 보상해야 하는 확정 거절이다. */
public class OrderResourceRejectedException extends BusinessException {

	public OrderResourceRejectedException(OrderErrorCode errorCode) {
		super(errorCode);
	}

	public OrderResourceRejectedException(OrderErrorCode errorCode, Throwable cause) {
		super(errorCode, cause);
	}
}
