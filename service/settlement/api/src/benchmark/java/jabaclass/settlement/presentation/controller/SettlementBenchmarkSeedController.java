package jabaclass.settlement.presentation.controller;

import java.io.IOException;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jabaclass.settlement.infrastructure.persistence.SettlementBenchmarkSeedRepository;
import lombok.RequiredArgsConstructor;

@Profile("benchmark-seed & dev")
@RestController
@RequiredArgsConstructor
public class SettlementBenchmarkSeedController {

	private final SettlementBenchmarkSeedRepository seedRepository;

	@PostMapping(path = "/api/v1/dev/settlements/benchmark/seed", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void seed(@RequestBody String plan,
		@RequestParam(name = "prepareHistory", defaultValue = "false") boolean prepareHistory,
		@RequestParam(name = "prepareCalculations", defaultValue = "false") boolean prepareCalculations)
		throws IOException {
		seedRepository.seed(plan, prepareHistory, prepareCalculations);
	}
}
