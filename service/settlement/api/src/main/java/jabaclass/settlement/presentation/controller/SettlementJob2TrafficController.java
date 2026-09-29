package jabaclass.settlement.presentation.controller;

import java.time.LocalDate;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jabaclass.settlement.application.service.SettlementJob2TrafficService;
import lombok.RequiredArgsConstructor;

@Profile("dev & benchmark-job2-shared-db")
@RestController
@RequestMapping("/api/v1/dev/settlements/benchmark/job2")
@RequiredArgsConstructor
public class SettlementJob2TrafficController {

	private final SettlementJob2TrafficService trafficService;

	@PostMapping("/target-events")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void targetEvent(
		@RequestParam UUID sellerId,
		@RequestParam UUID productId,
		@RequestParam long sequence,
		@RequestParam(defaultValue = "false") boolean refund,
		@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate occurredOn
	) {
		trafficService.register(sellerId, productId, sequence, occurredOn, refund);
	}
}
