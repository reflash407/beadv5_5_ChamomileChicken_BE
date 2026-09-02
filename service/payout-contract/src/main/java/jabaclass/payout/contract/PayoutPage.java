package jabaclass.payout.contract;

import java.util.List;

public record PayoutPage(boolean hasMore, int size, String nextCursor, List<PayoutResponse> items) {
}
