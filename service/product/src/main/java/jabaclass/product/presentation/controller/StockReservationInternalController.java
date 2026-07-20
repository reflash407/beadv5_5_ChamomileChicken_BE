package jabaclass.product.presentation.controller;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jabaclass.product.application.usecase.StockReservationUseCase;
import jabaclass.product.presentation.dto.request.StockReservationRequestDto;
import jabaclass.product.presentation.dto.response.StockReservationResponseDto;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/products/internal/stock-reservations")
public class StockReservationInternalController {

	private final StockReservationUseCase useCase;

	@PostMapping
	public StockReservationResponseDto reserve(@RequestBody StockReservationRequestDto q) {
		return useCase.reserve(q);
	}

	@PostMapping("/confirm")
	public StockReservationResponseDto confirm(@RequestBody StockReservationRequestDto q) {
		return useCase.confirm(q);
	}

	@PostMapping("/release")
	public StockReservationResponseDto release(@RequestBody StockReservationRequestDto q) {
		return useCase.release(q);
	}

	@PostMapping("/refund")
	public StockReservationResponseDto refund(@RequestBody StockReservationRequestDto q) {
		return useCase.refund(q);
	}

	@GetMapping("/{orderId}")
	public StockReservationResponseDto get(@PathVariable UUID orderId) {
		return useCase.get(orderId);
	}
}
