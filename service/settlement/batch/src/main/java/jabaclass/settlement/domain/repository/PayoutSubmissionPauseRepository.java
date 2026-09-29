package jabaclass.settlement.domain.repository;

import java.time.Instant;
import java.util.UUID;

public interface PayoutSubmissionPauseRepository {

	Pause find(String scope);

	void postpone(String scope, Instant resumeAt);

	boolean claimProbe(String scope, UUID token, Instant now, Instant until);

	void finishProbe(String scope, UUID token, Instant resumeAt);

	record Pause(Instant resumeAt, Instant probeUntil) {

		public Instant nextCheckAt() {
			return probeUntil != null && probeUntil.isAfter(resumeAt) ? probeUntil : resumeAt;
		}
	}
}
