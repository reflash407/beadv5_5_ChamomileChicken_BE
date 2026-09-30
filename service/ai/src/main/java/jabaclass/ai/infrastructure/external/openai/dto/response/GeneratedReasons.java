package jabaclass.ai.infrastructure.external.openai.dto.response;

import java.util.List;

public record GeneratedReasons(
	List<GeneratedReason> reasons
) {
}
