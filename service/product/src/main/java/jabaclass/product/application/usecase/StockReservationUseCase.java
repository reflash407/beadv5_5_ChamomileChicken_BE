package jabaclass.product.application.usecase;

import java.util.UUID;

import jabaclass.product.presentation.dto.request.StockReservationRequestDto;
import jabaclass.product.presentation.dto.response.StockReservationResponseDto;

public interface StockReservationUseCase {
	StockReservationResponseDto reserve(StockReservationRequestDto request);

	StockReservationResponseDto confirm(StockReservationRequestDto request);

	StockReservationResponseDto release(StockReservationRequestDto request);

	StockReservationResponseDto refund(StockReservationRequestDto request);

	StockReservationResponseDto get(UUID orderId);
}
