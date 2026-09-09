package jabaclass.ai.infrastructure.persistence.dto;

public record CachedUserProfile(
	float[] vector,
	String lastUpdatedAt,
	int version
) {
}
