package jabaclass.settlement.application.exception;

import java.time.Duration;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.PayoutErrorCode;

public final class PayoutLookupException extends BusinessException {

	private final Duration retryAfter;

	public PayoutLookupException(PayoutErrorCode errorCode, Duration retryAfter, Throwable cause) {
		super(errorCode, cause);
		this.retryAfter = retryAfter;
	}

	public Duration retryAfter() {
		return retryAfter;
	}
}
