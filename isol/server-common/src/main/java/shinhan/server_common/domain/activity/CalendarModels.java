package shinhan.server_common.domain.activity;

import java.time.LocalDate;
import java.util.List;

final class CalendarModels {
    private CalendarModels() {}

    enum Kind { SPENDING, ALLOWANCE, ALLOWANCE_SCHEDULED, SIM_BUY, SIM_SELL, SIM_EXCHANGE, LOAN_DISBURSEMENT, LOAN_REPAYMENT, LOAN_INSTALLMENT }
    enum Source { MANUAL, ALLOWANCE, ALLOWANCE_SCHEDULE, SIMULATION, LOAN }
    enum Direction { IN, OUT, EXCHANGE }
    record Item(String id, Kind kind, String state, Source source, String date, String title,
                String amount, String currency, Direction direction, String toAmount, String toCurrency,
                Integer relatedLoanId, Integer relatedAllowancePlanId) {}
    record Total(Kind kind, String currency, String amount) {}
    record Day(String date, int count, List<Kind> kinds, List<Total> totals) {}
    record SourceState(Source key, String status) {}
    record Month(String month, String timeZone, List<Day> days, List<Total> totals, List<SourceState> sources) {}
    record Items(String date, List<Item> items, boolean hasMore) {}
    record Draft(LocalDate date, int amountWon, String note) {
        Item view(String id) {
            return new Item(id, Kind.SPENDING, "RECORDED", Source.MANUAL, date.toString(),
                    note.isBlank() ? "생활 지출" : note, Integer.toString(amountWon), "KRW", Direction.OUT, null, null, null, null);
        }
    }
}
