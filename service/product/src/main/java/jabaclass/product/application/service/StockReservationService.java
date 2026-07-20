package jabaclass.product.application.service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.product.application.exception.ProductErrorCode;
import jabaclass.product.application.usecase.ProductUseCase;
import jabaclass.product.application.usecase.StockReservationUseCase;
import jabaclass.product.common.exception.BusinessException;
import jabaclass.product.common.exception.CommonErrorCode;
import jabaclass.product.domain.model.Product;
import jabaclass.product.domain.model.ProductUser;
import jabaclass.product.domain.model.Schedule;
import jabaclass.product.domain.model.status.ProductStatus;
import jabaclass.product.domain.model.status.ReservationStatus;
import jabaclass.product.domain.model.status.ReservedStatus;
import jabaclass.product.domain.repository.ProductUserRepository;
import jabaclass.product.domain.repository.ScheduleRepository;
import jabaclass.product.presentation.dto.request.StockReservationRequestDto;
import jabaclass.product.presentation.dto.response.StockReservationResponseDto;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional
public class StockReservationService implements StockReservationUseCase {

	private final ScheduleRepository scheduleRepository;
	private final ProductUseCase productUseCase;
	private final ProductUserRepository productUserRepository;

	@Override
	public StockReservationResponseDto reserve(StockReservationRequestDto request) {
		validate(request);
		Schedule schedule = lockSchedule(request.scheduleId());
		if (request.productId() == null || !request.productId().equals(schedule.getProductId())) {
			throw new BusinessException(ProductErrorCode.STOCK_SCHEDULE_UNAVAILABLE);
		}

		Optional<ProductUser> existing = productUserRepository.findByOrderId(request.orderId());
		if (existing.isPresent()) {
			ProductUser reservation = existing.get();
			verify(reservation, request);
			if (reservation.getStatus() == ReservationStatus.RELEASED
				|| reservation.getStatus() == ReservationStatus.REFUNDED) {
				throw new BusinessException(ProductErrorCode.STOCK_RESERVATION_CLOSED);
			}
			return StockReservationResponseDto.from(reservation);
		}

		if (!Instant.now().isBefore(request.paymentDeadline())) {
			throw new BusinessException(ProductErrorCode.STOCK_DEADLINE_PASSED);
		}
		validateAvailability(schedule);
		if (scheduleRepository.verification(request.quantity(), request.scheduleId()) != 1) {
			throw new BusinessException(ProductErrorCode.STOCK_INSUFFICIENT);
		}

		return create(request, ReservationStatus.RESERVED);
	}

	@Override
	public StockReservationResponseDto confirm(StockReservationRequestDto request) {
		validate(request);
		lockSchedule(request.scheduleId());
		ProductUser reservation = required(request);
		if (reservation.getStatus() == ReservationStatus.CONFIRMED
			|| reservation.getStatus() == ReservationStatus.REFUNDED) {
			return StockReservationResponseDto.from(reservation);
		}
		if (reservation.getStatus() != ReservationStatus.RESERVED) {
			throw new BusinessException(ProductErrorCode.STOCK_CONFIRM_NOT_ALLOWED);
		}
		reservation.changeStatus(ReservationStatus.CONFIRMED);
		return StockReservationResponseDto.from(reservation);
	}

	@Override
	public StockReservationResponseDto release(StockReservationRequestDto request) {
		validate(request);
		Optional<Schedule> schedule = scheduleRepository.findByIdWithLock(request.scheduleId());
		Optional<ProductUser> existing = productUserRepository.findByOrderId(request.orderId());
		if (existing.isEmpty()) {
			// 해제가 먼저 도착하면 같은 주문의 늦은 예약을 막는다.
			return create(request, ReservationStatus.RELEASED);
		}

		ProductUser reservation = existing.get();
		verify(reservation, request);
		if (reservation.getStatus() == ReservationStatus.RELEASED) {
			return StockReservationResponseDto.from(reservation);
		}
		if (reservation.getStatus() != ReservationStatus.RESERVED) {
			throw new BusinessException(ProductErrorCode.STOCK_RELEASE_NOT_ALLOWED);
		}
		if (schedule.isPresent()) {
			restore(reservation);
		}
		reservation.changeStatus(ReservationStatus.RELEASED);
		return StockReservationResponseDto.from(reservation);
	}

	@Override
	public StockReservationResponseDto refund(StockReservationRequestDto request) {
		validate(request);
		lockSchedule(request.scheduleId());
		ProductUser reservation = required(request);
		if (reservation.getStatus() == ReservationStatus.REFUNDED) {
			return StockReservationResponseDto.from(reservation);
		}
		if (reservation.getStatus() != ReservationStatus.CONFIRMED
			&& reservation.getStatus() != ReservationStatus.RESERVED) {
			throw new BusinessException(ProductErrorCode.STOCK_REFUND_NOT_ALLOWED);
		}
		restore(reservation);
		reservation.changeStatus(ReservationStatus.REFUNDED);
		return StockReservationResponseDto.from(reservation);
	}

	@Transactional(readOnly = true)
	@Override
	public StockReservationResponseDto get(UUID orderId) {
		return StockReservationResponseDto.from(findReservation(orderId));
	}

	private Schedule lockSchedule(UUID scheduleId) {
		return scheduleRepository.findByIdWithLock(scheduleId)
			.orElseThrow(() -> new BusinessException(CommonErrorCode.SCHDULES_NOT_FOUND));
	}

	private ProductUser required(StockReservationRequestDto request) {
		ProductUser reservation = findReservation(request.orderId());
		verify(reservation, request);
		return reservation;
	}

	private ProductUser findReservation(UUID orderId) {
		return productUserRepository.findByOrderId(orderId)
			.orElseThrow(() -> new BusinessException(ProductErrorCode.STOCK_RESERVATION_NOT_FOUND));
	}

	private StockReservationResponseDto create(StockReservationRequestDto request, ReservationStatus status) {
		ProductUser reservation = ProductUser.builder()
			.orderId(request.orderId())
			.productScheduleId(request.scheduleId())
			.userId(request.userId())
			.guestCount(request.quantity())
			.status(status)
			.build();
		return StockReservationResponseDto.from(productUserRepository.save(reservation));
	}

	private void restore(ProductUser reservation) {
		if (scheduleRepository.restoreReservationCapacity(reservation.getProductScheduleId(),
			reservation.getGuestCount()) != 1) {
			throw new BusinessException(CommonErrorCode.RESTORE_INVENTORY_FAILED);
		}
		reservation.changeRestoreStatus(1);
	}

	private void validateAvailability(Schedule schedule) {
		Product product = productUseCase.findByIdOrThrow(schedule.getProductId());
		if (schedule.getDeleteDt() != null || schedule.getStatus() == ReservedStatus.CLOSED
			|| product.getDeleteDt() != null || product.getStatus() != ProductStatus.ENABLE
			|| !schedule.getScheduleDt().atTime(schedule.getStartTime())
				.isAfter(LocalDateTime.now(ZoneId.of("Asia/Seoul")))) {
			throw new BusinessException(ProductErrorCode.STOCK_SCHEDULE_UNAVAILABLE);
		}
	}

	private void validate(StockReservationRequestDto request) {
		if (request.orderId() == null || request.userId() == null || request.scheduleId() == null
			|| request.quantity() <= 0 || request.paymentDeadline() == null) {
			throw new BusinessException(ProductErrorCode.STOCK_REQUEST_INVALID);
		}
	}

	private void verify(ProductUser reservation, StockReservationRequestDto request) {
		if (!reservation.getUserId().equals(request.userId())
			|| !reservation.getProductScheduleId().equals(request.scheduleId())
			|| reservation.getGuestCount() != request.quantity()) {
			throw new BusinessException(ProductErrorCode.STOCK_RESERVATION_MISMATCH);
		}
	}
}
