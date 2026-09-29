package jabaclass.settlement.domain.model.payout;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** 공급사 범위별 POST 재개 시점과 검증 호출 선점. */
@Entity
@Table(name = "payout_submission_pauses")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PayoutSubmissionPause {

	@Id
	@Column(name = "provider_scope")
	private String providerScope;

	private Instant resumeAt;
	private UUID probeToken;
	private Instant probeUntil;
}
