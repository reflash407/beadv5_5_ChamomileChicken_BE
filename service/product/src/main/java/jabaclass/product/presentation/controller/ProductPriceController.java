package jabaclass.product.presentation.controller;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jabaclass.product.application.usecase.ProductPricingUseCase;
import jabaclass.product.presentation.dto.response.ProductPriceQuoteResponseDto;
import jabaclass.product.presentation.dto.response.ScheduleCheckoutResponseDto;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/products")
public class ProductPriceController {

	private final ProductPricingUseCase pricing;

	@GetMapping("/{productId}/price-quote")
	public ProductPriceQuoteResponseDto quote(
		@PathVariable UUID productId, @RequestParam(defaultValue = "1") int quantity) {
		return pricing.get(productId, quantity);
	}

	@GetMapping("/schedules/{scheduleId}/checkout")
	public ScheduleCheckoutResponseDto checkout(@PathVariable UUID scheduleId, @RequestParam int quantity) {
		return pricing.checkout(scheduleId, quantity);
	}
}
