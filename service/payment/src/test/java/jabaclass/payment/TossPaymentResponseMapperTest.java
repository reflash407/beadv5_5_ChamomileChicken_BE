package jabaclass.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.payment.common.error.PaymentErrorCode;
import jabaclass.payment.common.error.PaymentException;
import jabaclass.payment.infrastructure.external.toss.TossPaymentResponseMapper;

class TossPaymentResponseMapperTest {

	private final TossPaymentResponseMapper mapper = new TossPaymentResponseMapper(new ObjectMapper());

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {
		" ",
		"{",
		"{\"status\":\"DONE\"}",
		"{\"totalAmount\":\"30000\"}",
		"{\"totalAmount\":30000,\"approvedAt\":\"invalid-time\"}",
		"{\"totalAmount\":30000,\"cancels\":[{}]}"
	})
	void rejectsMalformedPgResponsesWithThePaymentErrorCode(String body) {
		assertThatThrownBy(() -> mapper.map(body))
			.isInstanceOfSatisfying(PaymentException.class,
				exception -> assertThat(exception.getErrorCode()).isEqualTo(PaymentErrorCode.PG_RESPONSE_INVALID));
	}
}
