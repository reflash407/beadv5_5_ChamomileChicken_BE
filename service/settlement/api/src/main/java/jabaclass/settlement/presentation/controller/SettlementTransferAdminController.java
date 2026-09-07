package jabaclass.settlement.presentation.controller;

import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jabaclass.settlement.application.dto.SettlementTransferAttemptResponse;
import jabaclass.settlement.application.usecase.SettlementTransferAdminUseCase;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/internal-batch/settlements")
public class SettlementTransferAdminController {

	private final SettlementTransferAdminUseCase transferAdmin;

	@GetMapping("/{id}/transfer-attempts")
	public Page<SettlementTransferAttemptResponse> attempts(
		@PathVariable UUID id,
		@RequestParam(defaultValue = "0") int page,
		@RequestParam(defaultValue = "20") int size
	) {
		return transferAdmin.attempts(id, page, size);
	}

	@PostMapping("/{id}/transfer-check")
	public SettlementStatus check(@PathVariable UUID id) {
		return transferAdmin.status(id);
	}

	@PostMapping("/{id}/transfer-retry")
	public String retry(@PathVariable UUID id) {
		transferAdmin.prepareFailedRetry(id);

		return "재송금 대상 등록 완료. 다음 송금 Job에서 새 업무 키로 처리합니다.";
	}
}
