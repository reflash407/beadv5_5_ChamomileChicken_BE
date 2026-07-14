package jabaclass.product.application.exception;

import jabaclass.product.common.exception.BusinessException;

public class FileException extends BusinessException {

	public FileException(FileErrorCode errorCode) {
		super(errorCode);
	}
}
