package jabaclass.settlement.infrastructure.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.domain.repository.PayoutSubmissionPauseRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class PayoutSubmissionPauseJdbcRepository implements PayoutSubmissionPauseRepository {

	private final NamedParameterJdbcTemplate jdbc;

	@Override
	public Pause find(String scope) {
		return jdbc.query("""
			SELECT resume_at, probe_until FROM payout_submission_pauses
			WHERE provider_scope = :scope AND resume_at IS NOT NULL
			""", Map.of("scope", scope), (row, number) -> new Pause(
			row.getObject("resume_at", OffsetDateTime.class).toInstant(),
			toInstant(row.getObject("probe_until", OffsetDateTime.class))
		)).stream().findFirst().orElse(null);
	}

	@Override
	public void postpone(String scope, Instant resumeAt) {
		Map<String, Object> parameters = Map.of("scope", scope, "resumeAt", utc(resumeAt));
		if (extendPause(parameters) == 1) {
			return;
		}
		try {
			jdbc.update("""
				INSERT INTO payout_submission_pauses (provider_scope, resume_at) VALUES (:scope, :resumeAt)
				""", parameters);
		} catch (DuplicateKeyException concurrentInsert) {
			extendPause(parameters);
		}
	}

	private int extendPause(Map<String, Object> parameters) {
		return jdbc.update("""
			UPDATE payout_submission_pauses
			SET resume_at = GREATEST(resume_at, :resumeAt), probe_token = NULL, probe_until = NULL
			WHERE provider_scope = :scope
			""", parameters);
	}

	@Override
	public boolean claimProbe(String scope, UUID token, Instant now, Instant until) {
		return jdbc.update("""
			UPDATE payout_submission_pauses
			SET probe_token = :token, probe_until = :until
			WHERE provider_scope = :scope AND resume_at <= :now
			    AND (probe_until IS NULL OR probe_until <= :now)
			""", Map.of("scope", scope, "token", token, "now", utc(now), "until", utc(until))) == 1;
	}

	@Override
	public void finishProbe(String scope, UUID token, Instant resumeAt) {
		jdbc.update("""
			UPDATE payout_submission_pauses
			SET resume_at = :resumeAt, probe_token = NULL, probe_until = NULL
			WHERE provider_scope = :scope AND probe_token = :token
			""", new MapSqlParameterSource("scope", scope)
			.addValue("token", token)
			.addValue("resumeAt", resumeAt == null ? null : utc(resumeAt)));
	}

	private static Instant toInstant(OffsetDateTime timestamp) {
		return timestamp == null ? null : timestamp.toInstant();
	}

	private static OffsetDateTime utc(Instant timestamp) {
		return timestamp.atOffset(ZoneOffset.UTC);
	}
}
