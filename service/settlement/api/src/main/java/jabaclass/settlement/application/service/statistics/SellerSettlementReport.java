package jabaclass.settlement.application.service.statistics;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record SellerSettlementReport(
	Period period,
	LocalDate from,
	LocalDate to,
	LocalDate calculatedThrough,
	Amounts summary,
	List<PeriodRow> rows,
	Page page
) {
	public enum Period {
		DAY, WEEK, MONTH
	}

	public record Amounts(
		long paymentCount,
		long refundCount,
		long calculationCompletedCount,
		BigDecimal paymentBase,
		BigDecimal refundBase,
		BigDecimal feeAmount,
		BigDecimal netAmount,
		long sellingClassCount
	) {
		public static Amounts empty() {
			return new Amounts(0, 0, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0);
		}
	}

	public record PeriodRow(LocalDate from, LocalDate to, Amounts amounts) {
	}

	public record Page(int number, int size, long totalPeriods) {
	}

	public record RowsPage(int number, int size, List<PeriodRow> rows) {
	}
}
