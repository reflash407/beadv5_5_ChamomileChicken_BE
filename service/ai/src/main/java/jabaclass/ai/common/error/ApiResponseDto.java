package jabaclass.ai.common.error;

import org.springframework.http.HttpStatus;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponseDto(
	HttpStatus status,
	String message
) {
}
