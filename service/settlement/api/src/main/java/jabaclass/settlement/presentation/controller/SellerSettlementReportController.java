package jabaclass.settlement.presentation.controller;

import java.time.LocalDate;
import java.util.UUID;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jabaclass.settlement.application.service.statistics.SellerSettlementReport;
import jabaclass.settlement.application.service.statistics.SellerSettlementReport.Period;
import jabaclass.settlement.application.service.statistics.SellerSettlementReport.RowsPage;
import jabaclass.settlement.common.auth.CurrentUser;
import jabaclass.settlement.infrastructure.persistence.statistics.SellerSettlementReportJdbcRepository;
import jabaclass.settlement.infrastructure.persistence.statistics.SellerSettlementReportJdbcRepository.Result;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/settlements/me/report")
@RequiredArgsConstructor
public class SellerSettlementReportController {

	private final SellerSettlementReportJdbcRepository repository;

	@GetMapping
	public SellerSettlementReport get(
		@CurrentUser UUID sellerId,
		@RequestParam(defaultValue = "DAY") Period period,
		@RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
		@RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to,
		@RequestParam(defaultValue = "0") int page,
		@RequestParam(defaultValue = "20") int size
	) {
		validatePage(from, to, page, size);
		return response(repository.read(sellerId, period, from, to, page, size));
	}

	@GetMapping("/rows")
	public RowsPage getRows(
		@CurrentUser UUID sellerId,
		@RequestParam(defaultValue = "DAY") Period period,
		@RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
		@RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to,
		@RequestParam(defaultValue = "0") int page,
		@RequestParam(defaultValue = "20") int size
	) {
		validatePage(from, to, page, size);
		return response(repository.readRows(sellerId, period, from, to, page, size));
	}

	private static void validatePage(LocalDate from, LocalDate to, int page, int size) {
		if (from.isAfter(to) || from.getYear() < 1 || to.getYear() > 9999 || page < 0 || size < 1 || size > 100) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "조회 기간과 페이지 범위를 확인해주세요.");
		}
	}

	private static <T> T response(Result<T> result) {
		if (result.rebuilding()) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "선택한 기간의 정산을 재계산하고 있습니다.");
		}
		return result.report();
	}
}
