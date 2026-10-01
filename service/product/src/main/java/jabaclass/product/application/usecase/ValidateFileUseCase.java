package jabaclass.product.application.usecase;

import java.util.UUID;

import jabaclass.product.application.dto.FileConfirmResponse;

public interface ValidateFileUseCase {
	FileConfirmResponse validateAndConfirm(UUID fileId);
}
