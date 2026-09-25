package jabaclass.ai.infrastructure.external.openai.dto.response;

import java.util.UUID;

public record GeneratedReason(
	UUID productId,
	String reason
) {
}
