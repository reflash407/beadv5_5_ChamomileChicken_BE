package jabaclass.tosspayoutmock.domain.model.payout;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = lombok.AccessLevel.PROTECTED)
@Table(name = "mock_payout_submissions")
public class MockPayoutSubmission {

	@Id
	private String idempotencyKey;

	@Column(nullable = false, columnDefinition = "text")
	private String requestPayload;

	@Column(nullable = false, columnDefinition = "text")
	private String responsePayload;

	private int httpStatus;

	@Column(nullable = false)
	private Instant createdAt;

	public MockPayoutSubmission(String key, String request, String response, int httpStatus, Instant now) {
		idempotencyKey = key;
		requestPayload = request;
		responsePayload = response;
		this.httpStatus = httpStatus;
		createdAt = now;
	}
}
