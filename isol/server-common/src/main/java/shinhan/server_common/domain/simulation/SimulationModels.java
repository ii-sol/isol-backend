package shinhan.server_common.domain.simulation;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class SimulationModels {
    private SimulationModels() {}

    public enum Currency {
        KRW(0), USD(2);

        private final int scale;

        Currency(int scale) {
            this.scale = scale;
        }

        int scale() {
            return scale;
        }
    }

    public enum Side { BUY, SELL }
    public enum Decision { APPROVE, REJECT }
    public enum Status { AWAITING_APPROVAL, FILLED, REJECTED, EXPIRED }

    public record Balance(Currency currency, String available) {}
    public record Position(String instrumentId, String name, Currency currency, long quantity, String averagePrice) {}
    public record Order(String id, String instrumentId, String name, Side side, long quantity,
                        Currency currency, String price, String total, Status status, String createdAt,
                        String filledAt, String approvalExpiresAt, boolean canDecide) {}
    public record Exchange(String id, Currency fromCurrency, Currency toCurrency, String fromAmount,
                           String toAmount, String rate, String createdAt) {}
    public record Account(long childId, List<Balance> balances, List<Position> positions,
                          List<Order> orders, List<Exchange> exchanges) {}
    public record FxQuote(String id, Currency fromCurrency, Currency toCurrency, String fromAmount,
                          String toAmount, String rate, String rateDate, String expiresAt) {}
    public record Preview(String id, String instrumentId, Side side, long quantity, Currency currency,
                          String price, String total, String expiresAt, boolean approvalRequired) {}

    static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "이 모의계좌 또는 주문에 접근할 수 없어요.");
    }

    static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }
}
