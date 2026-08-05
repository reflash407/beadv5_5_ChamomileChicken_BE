package jabaclass.settlement.domain.model.settlement;

import java.math.BigDecimal;

public record SettlementFeeLine(long rateMicros, BigDecimal base, BigDecimal fee, long count) {

	/** 기존 계산 상세에 적용 요율이 기록되지 않은 경우. 0%와 구분한다. */
	public static final long UNRECORDED = -1;

	public static long rateMicros(BigDecimal rate) {
		return rate == null ? UNRECORDED : rate.movePointRight(6).longValueExact();
	}

	public static BigDecimal appliedRate(long rateMicros) {
		return rateMicros == UNRECORDED ? null : BigDecimal.valueOf(rateMicros, 6);
	}
}
