package jabaclass.user.deposit.presentation.controller;

import jabaclass.user.deposit.application.usecase.DepositHoldUseCase;
import jabaclass.user.deposit.presentation.dto.request.DepositHoldRequestDto;
import jabaclass.user.deposit.presentation.dto.response.DepositHoldResponseDto;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/deposits/internal/holds")
public class DepositHoldInternalController {
    private final DepositHoldUseCase service;

    @PostMapping
    public DepositHoldResponseDto hold(@RequestBody DepositHoldRequestDto q) {
        return service.hold(q);
    }

    @PostMapping("/capture")
    public DepositHoldResponseDto capture(@RequestBody DepositHoldRequestDto q) {
        return service.capture(q);
    }

    @PostMapping("/release")
    public DepositHoldResponseDto release(@RequestBody DepositHoldRequestDto q) {
        return service.release(q);
    }

    @PostMapping("/refund")
    public DepositHoldResponseDto refund(@RequestBody DepositHoldRequestDto q) {
        return service.refund(q);
    }

    @GetMapping("/{orderId}")
    public DepositHoldResponseDto get(@PathVariable UUID orderId) {
        return service.get(orderId);
    }
}
