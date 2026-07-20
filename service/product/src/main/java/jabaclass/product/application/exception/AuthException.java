package jabaclass.product.application.exception;

import jabaclass.product.common.exception.BusinessException;

public class AuthException extends BusinessException {

	public AuthException(AuthErrorCode errorCode) {
		super(errorCode);
	}
}
