package jabaclass.settlement.infrastructure.persistence.statistics;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.application.service.statistics.SellerSettlementReport;
import jabaclass.settlement.application.service.statistics.SellerSettlementReport.Amounts;
import jabaclass.settlement.application.service.statistics.SellerSettlementReport.Page;
import jabaclass.settlement.application.service.statistics.SellerSettlementReport.Period;
import jabaclass.settlement.application.service.statistics.SellerSettlementReport.PeriodRow;
import jabaclass.settlement.application.service.statistics.SellerSettlementReport.RowsPage;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SellerSettlementReportJdbcRepository {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	private final NamedParameterJdbcTemplate jdbc;

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Result<SellerSettlementReport> read(UUID sellerId, Period period, LocalDate from, LocalDate to,
		int page, int size) {
		Cutoff cutoff = readCutoff(from, to);
		LocalDate through = cutoff.through();

		if (!cutoff.covers(from)) {
			return new Result<>(new SellerSettlementReport(
				period, from, to, through, Amounts.empty(), List.of(), new Page(page, size, 0)
			), false);
		}

		if (cutoff.rebuilding()) {
			return new Result<>(null, true);
		}

		LocalDate effectiveTo = cutoff.endWithin(to);
		Map<String, Object> parameters = parameters(sellerId, period, from, effectiveTo, page, size);
		ReportData data = readGrouped(parameters);
		List<PeriodRow> rows = reportRows(data.rows(), period, from, effectiveTo);
		return new Result<>(new SellerSettlementReport(
			period, from, to, through, data.summary(), rows, new Page(page, size, data.totalPeriods())
		), false);
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Result<RowsPage> readRows(UUID sellerId, Period period, LocalDate from, LocalDate to, int page, int size) {
		Cutoff cutoff = readCutoff(from, to);
		if (!cutoff.covers(from)) {
			return new Result<>(new RowsPage(page, size, List.of()), false);
		}
		if (cutoff.rebuilding()) {
			return new Result<>(null, true);
		}

		LocalDate effectiveTo = cutoff.endWithin(to);
		Map<String, Object> parameters = parameters(sellerId, period, from, effectiveTo, page, size);
		List<Bucket> rows = readBuckets(SellerSettlementReportQueries.SELECTED_PAGE_ROWS, parameters);
		return new Result<>(new RowsPage(page, size, reportRows(rows, period, from, effectiveTo)), false);
	}

	private Cutoff readCutoff(LocalDate from, LocalDate to) {
		Map<String, String> months = Map.of(
			"fromMonth", YearMonth.from(from).toString(),
			"toMonth", YearMonth.from(to).toString()
		);
		return jdbc.query(SellerSettlementReportQueries.CUTOFF, months, (row, number) -> new Cutoff(
			row.getObject("business_date", LocalDate.class), row.getBoolean("rebuilding")
		)).stream().findFirst().orElse(new Cutoff(null, false));
	}

	private static Map<String, Object> parameters(UUID sellerId, Period period, LocalDate from, LocalDate to,
		int page, int size) {
		return Map.of(
			"sellerId", sellerId,
			"fromMonth", YearMonth.from(from).toString(),
			"toMonth", YearMonth.from(to).toString(),
			"fromUtc", utcStart(from),
			"toUtc", utcStart(to.plusDays(1)),
			"unit", period.name().toLowerCase(Locale.ROOT),
			"size", size,
			"offset", (long) page * size
		);
	}

	private List<Bucket> readBuckets(String query, Map<String, Object> parameters) {
		return jdbc.query(query, parameters, (row, number) -> new Bucket(
			row.getObject("period_start", LocalDate.class), amounts(row)
		));
	}

	private ReportData readGrouped(Map<String, Object> parameters) {
		List<GroupedRow> result = jdbc.query(SellerSettlementReportQueries.GROUPED_REPORT, parameters, (row, number) -> new GroupedRow(
			row.getObject("period_start", LocalDate.class), row.getLong("total_periods"), amounts(row)
		));
		GroupedRow summary = result.getFirst();
		List<Bucket> rows = result.stream().skip(1)
			.map(row -> new Bucket(row.periodStart(), row.amounts()))
			.toList();
		return new ReportData(summary.amounts(), summary.totalPeriods(), rows);
	}

	private static List<PeriodRow> reportRows(List<Bucket> rows, Period period, LocalDate from, LocalDate to) {
		return rows.stream().map(row -> reportRow(row, period, from, to)).toList();
	}

	private static PeriodRow reportRow(Bucket row, Period period, LocalDate from, LocalDate to) {
		LocalDate start = row.periodStart();
		LocalDate end = switch (period) {
			case DAY -> start;
			case WEEK -> start.plusDays(6);
			case MONTH -> YearMonth.from(start).atEndOfMonth();
		};
		return new PeriodRow(start.isBefore(from) ? from : start, end.isAfter(to) ? to : end, row.amounts());
	}

	private static Amounts amounts(ResultSet row) throws SQLException {
		return new Amounts(
			row.getLong("payment_count"),
			row.getLong("refund_count"),
			row.getLong("calculation_completed_count"),
			row.getBigDecimal("payment_base"),
			row.getBigDecimal("refund_base"),
			row.getBigDecimal("fee_amount"),
			row.getBigDecimal("net_amount"),
			row.getLong("selling_class_count")
		);
	}

	private static LocalDateTime utcStart(LocalDate date) {
		return date.atStartOfDay(SEOUL).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
	}

	public record Result<T>(T report, boolean rebuilding) {
	}

	private record Cutoff(LocalDate through, boolean rebuilding) {
		boolean covers(LocalDate start) {
			return through != null && !through.isBefore(start);
		}

		LocalDate endWithin(LocalDate end) {
			return through.isBefore(end) ? through : end;
		}
	}

	private record Bucket(LocalDate periodStart, Amounts amounts) {
	}

	private record GroupedRow(LocalDate periodStart, long totalPeriods, Amounts amounts) {
	}

	private record ReportData(Amounts summary, long totalPeriods, List<Bucket> rows) {
	}
}
