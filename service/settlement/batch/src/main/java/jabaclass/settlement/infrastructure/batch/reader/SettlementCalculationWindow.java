package jabaclass.settlement.infrastructure.batch.reader;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;

import jabaclass.settlement.application.exception.SettlementBatchErrorCode;
import jabaclass.settlement.common.error.BusinessException;

public record SettlementCalculationWindow(
	String month,
	LocalDate businessDate,
	Instant inputCutoffAt
) {

	public static final String BUSINESS_DATE_PARAMETER = "businessDate";
	public static final String INPUT_CUTOFF_PARAMETER = "inputCutoffAt";
	private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");

	public static SettlementCalculationWindow resolve(
		String month,
		String businessDate,
		String inputCutoffAt,
		Instant requestedAt
	) {
		try {
			YearMonth settlementMonth = YearMonth.parse(month);
			LocalDate yesterday = requestedAt.atZone(BUSINESS_ZONE).toLocalDate().minusDays(1);
			LocalDate date = businessDate == null || businessDate.isBlank()
				? defaultBusinessDate(settlementMonth, yesterday)
				: LocalDate.parse(businessDate);
			Instant cutoff = inputCutoffAt == null || inputCutoffAt.isBlank()
				? requestedAt
				: OffsetDateTime.parse(inputCutoffAt).toInstant();

			if (!YearMonth.from(date).equals(settlementMonth) || date.isAfter(yesterday)) {
				throw new BusinessException(
					SettlementBatchErrorCode.SETTLEMENT_BATCH_PARAMETER_INVALID,
					"처리 기준일은 해당 정산월의 끝난 날짜여야 합니다."
				);
			}
			if (cutoff.isBefore(endOfBusinessDate(date)) || cutoff.isAfter(requestedAt)) {
				throw new BusinessException(
					SettlementBatchErrorCode.SETTLEMENT_BATCH_PARAMETER_INVALID,
					"적재 마감은 처리 기준일 종료부터 배치 실행 시각 사이여야 합니다."
				);
			}
			return new SettlementCalculationWindow(month, date, cutoff);
		} catch (DateTimeParseException e) {
			throw new BusinessException(SettlementBatchErrorCode.SETTLEMENT_BATCH_PARAMETER_INVALID, e);
		}
	}

	public LocalDateTime occurredBefore() {
		return LocalDateTime.ofInstant(endOfBusinessDate(businessDate), ZoneOffset.UTC);
	}

	public LocalDateTime createdBefore() {
		// 기존 JPA 감사 컬럼의 로컬 시각 저장 방식과 맞춘다.
		return LocalDateTime.ofInstant(inputCutoffAt, ZoneId.systemDefault());
	}

	public LocalDateTime calculatedBefore() {
		return LocalDateTime.ofInstant(inputCutoffAt, ZoneOffset.UTC);
	}

	private static LocalDate defaultBusinessDate(YearMonth month, LocalDate yesterday) {
		LocalDate monthEnd = month.atEndOfMonth();
		return yesterday.isBefore(monthEnd) ? yesterday : monthEnd;
	}

	static Instant endOfBusinessDate(LocalDate date) {
		return date.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant();
	}
}
