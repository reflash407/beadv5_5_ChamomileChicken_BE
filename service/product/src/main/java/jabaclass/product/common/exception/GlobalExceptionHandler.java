package jabaclass.product.common.exception;

import java.time.format.DateTimeParseException;
import java.util.stream.Collectors;

import org.springframework.beans.TypeMismatchException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

	@ExceptionHandler(BusinessException.class)
	public ResponseEntity<ApiResponseDto<Void>> handleBusinessException(BusinessException ex) {
		return ResponseEntity.status(ex.getStatus())
			.body(ApiResponseDto.fail(ex.getStatus(), ex.getMessage()));
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ApiResponseDto<Void>> handleValidationException(MethodArgumentNotValidException ex) {
		String message = ex.getBindingResult().getFieldErrors().stream()
			.map(error -> error.getDefaultMessage())
			.collect(Collectors.joining(", "));
		if (message.isBlank()) {
			message = CommonErrorCode.INVALID_PARAMETER.getMessage();
		}
		return ResponseEntity.badRequest().body(ApiResponseDto.fail(HttpStatus.BAD_REQUEST, message));
	}

	@ExceptionHandler({TypeMismatchException.class, HttpMessageNotReadableException.class, ConstraintViolationException.class})
	public ResponseEntity<ApiResponseDto<Void>> handleInvalidRequest() {
		CommonErrorCode error = CommonErrorCode.INVALID_PARAMETER;
		return ResponseEntity.status(error.getStatus())
			.body(ApiResponseDto.fail(error.getStatus(), error.getMessage()));
	}

	@ExceptionHandler(DateTimeParseException.class)
	public ResponseEntity<ApiResponseDto<Void>> handleInvalidDate() {
		CommonErrorCode error = CommonErrorCode.INVALID_DATE_FORMAT;
		return ResponseEntity.status(error.getStatus())
			.body(ApiResponseDto.fail(error.getStatus(), error.getMessage()));
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ApiResponseDto<Void>> handleServerError(Exception ex) {
		if (ex instanceof ErrorResponse response && response.getStatusCode().is4xxClientError()) {
			HttpStatus status = HttpStatus.valueOf(response.getStatusCode().value());
			return ResponseEntity.status(status)
				.body(ApiResponseDto.fail(status, response.getBody().getDetail()));
		}

		log.error("요청 처리 실패", ex);
		CommonErrorCode error = CommonErrorCode.INTERNAL_SERVER_ERROR;
		return ResponseEntity.status(error.getStatus())
			.body(ApiResponseDto.fail(error.getStatus(), error.getMessage()));
	}
}
