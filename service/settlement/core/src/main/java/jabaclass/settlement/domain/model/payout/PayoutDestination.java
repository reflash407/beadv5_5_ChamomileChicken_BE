package jabaclass.settlement.domain.model.payout;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = lombok.AccessLevel.PROTECTED)
@Table(name = "settlement_payout_destinations")
public class PayoutDestination {

	@Id
	private UUID sellerId;

	@Column(nullable = false, unique = true)
	private String destination;

	@Column(nullable = false)
	private boolean enabled;

	public PayoutDestination(UUID sellerId, String destination) {
		this.sellerId = sellerId;
		this.destination = destination;
		enabled = true;
	}
}
