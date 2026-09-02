package jabaclass.settlement.common.error;

import org.springframework.http.HttpStatus;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum PayoutErrorCode implements ErrorCode {
	PAYOUT_CONFIGURATION_INVALID(HttpStatus.INTERNAL_SERVER_ERROR, "지급대행 설정이 올바르지 않습니다."),
	PAYOUT_REQUEST_ENCODING_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "지급대행 요청을 만들 수 없습니다."),
	PAYOUT_LOOKUP_FAILED(HttpStatus.BAD_GATEWAY, "지급대행 조회에 실패했습니다."),
	PAYOUT_LOOKUP_INVALID_RESPONSE(HttpStatus.BAD_GATEWAY, "지급대행 조회 응답이 올바르지 않습니다."),
	PAYOUT_WEBHOOK_SIGNATURE_INVALID(HttpStatus.UNAUTHORIZED, "지급대행 웹훅 서명이 올바르지 않습니다."),
	PAYOUT_WEBHOOK_INVALID(HttpStatus.BAD_REQUEST, "지급대행 웹훅 본문이 올바르지 않습니다.");

	private final HttpStatus status;
	private final String message;
}
