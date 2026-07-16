package jabaclass.product.application.usecase;

import java.util.UUID;

import jabaclass.product.presentation.dto.request.UploadRequestDto;
import jabaclass.product.presentation.dto.response.UploadResponseDto;

public interface RequestUploadUseCase {
	UploadResponseDto requestUpload(UUID userId, UploadRequestDto requestDto);
}
