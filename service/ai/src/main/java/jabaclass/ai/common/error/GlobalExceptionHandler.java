package jabaclass.ai.common.error;

import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

	@ExceptionHandler(BusinessException.class)
	public ResponseEntity<ApiResponseDto> handleBusinessException(BusinessException ex) {
		return ResponseEntity
			.status(ex.getStatus())
			.body(new ApiResponseDto(ex.getStatus(), ex.getMessage()));
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ApiResponseDto> handleServerError(Exception ex) {
		log.error("Internal Server Error", ex);
		return ResponseEntity
			.status(HttpStatus.INTERNAL_SERVER_ERROR)
			.body(new ApiResponseDto(
				CommonErrorCode.INTERNAL_SERVER_ERROR.getStatus(),
				CommonErrorCode.INTERNAL_SERVER_ERROR.getMessage()
			));
	}
}
