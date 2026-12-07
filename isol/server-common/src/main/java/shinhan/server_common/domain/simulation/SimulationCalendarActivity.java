package shinhan.server_common.domain.simulation;

import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import shinhan.server_common.domain.simulation.SimulationModels.Exchange;
import shinhan.server_common.domain.simulation.SimulationModels.Order;

@Service
public class SimulationCalendarActivity {
    private final SimulationLedger ledger;

    SimulationCalendarActivity(SimulationLedger ledger) {
        this.ledger = ledger;
    }

    public Activity confirmed(long childId, Instant start, Instant end) {
        return new Activity(ledger.fillsBetween(childId, start, end), ledger.exchangesBetween(childId, start, end));
    }

    public record Activity(List<Order> fills, List<Exchange> exchanges) {}
}
