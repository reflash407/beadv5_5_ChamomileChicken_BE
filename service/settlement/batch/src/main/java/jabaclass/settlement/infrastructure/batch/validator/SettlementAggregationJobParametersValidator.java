package jabaclass.settlement.infrastructure.batch.validator;

import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersValidator;

/** 종료된 정산월만 집계할 수 있다. */
public class SettlementAggregationJobParametersValidator implements JobParametersValidator {

	@Override
	public void validate(JobParameters parameters) throws InvalidJobParametersException {
		String settlementMonth = parameters.getString("settlementMonth");
		if (settlementMonth == null) {
			throw new InvalidJobParametersException("집계월은 필수입니다.");
		}

		YearMonth month;
		try {
			month = YearMonth.parse(settlementMonth);
		} catch (DateTimeParseException exception) {
			throw new InvalidJobParametersException("집계월이 올바르지 않습니다: " + exception.getMessage());
		}
		if (!month.isBefore(YearMonth.now(ZoneId.of("Asia/Seoul")))) {
			throw new InvalidJobParametersException("종료된 월만 집계할 수 있습니다.");
		}
	}
}
