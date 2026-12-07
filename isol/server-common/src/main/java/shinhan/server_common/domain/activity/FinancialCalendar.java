package shinhan.server_common.domain.activity;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.AccountAllowanceActivity;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences;
import shinhan.server_common.domain.loan.service.LoanCalendarActivity;
import shinhan.server_common.domain.simulation.SimulationCalendarActivity;
import shinhan.server_common.domain.simulation.SimulationModels.Side;
import shinhan.server_common.domain.user.service.FamilyAccess;

import static shinhan.server_common.domain.activity.CalendarModels.*;

@Service
class FinancialCalendar {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final FamilyAccess family;
    private final AccountAllowanceActivity allowance;
    private final SimulationCalendarActivity simulation;
    private final LoanCalendarActivity loans;
    private final MonthlyAllowanceOccurrences recurring;
    private final ObjectProvider<SpendingRecords> records;

    FinancialCalendar(FamilyAccess family, AccountAllowanceActivity allowance, SimulationCalendarActivity simulation,
                      LoanCalendarActivity loans, MonthlyAllowanceOccurrences recurring,
                      ObjectProvider<SpendingRecords> records) {
        this.family = family;
        this.allowance = allowance;
        this.simulation = simulation;
        this.loans = loans;
        this.recurring = recurring;
        this.records = records;
    }

    Month month(long actor, Long childId, YearMonth month) {
        LocalDate start = month.atDay(1);
        Snapshot snapshot = snapshot(actor, authorizedSubject(actor, childId), start, start.plusMonths(1));
        Map<String, List<Item>> byDate = new LinkedHashMap<>();
        snapshot.items().forEach(item -> byDate.computeIfAbsent(item.date(), date -> new ArrayList<>()).add(item));
        List<Day> days = byDate.entrySet().stream()
                .map(entry -> new Day(entry.getKey(), entry.getValue().size(),
                        entry.getValue().stream().map(Item::kind).distinct().toList(), totals(entry.getValue())))
                .toList();
        return new Month(month.toString(), SEOUL.getId(), days, totals(snapshot.items()), snapshot.sources());
    }

    Items items(long actor, Long childId, LocalDate date, int page, int size) {
        if (page < 0 || page > 20_000 || size < 1 || size > 50) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "조회 범위를 확인해주세요.");
        }
        var items = snapshot(actor, authorizedSubject(actor, childId), date, date.plusDays(1)).items();
        int start = Math.min(page * size, items.size());
        int end = Math.min(start + size, items.size());
        return new Items(date.toString(), items.subList(start, end), end < items.size());
    }

    Item create(long actor, String requestKey, LocalDate date, Integer amount, String note) {
        family.requireChild(actor);
        return requireRecords().create(actor, requestKey, draft(date, amount, note));
    }

    Item update(long actor, String id, LocalDate date, Integer amount, String note) {
        family.requireChild(actor);
        return requireRecords().update(actor, recordId(id), draft(date, amount, note));
    }

    void delete(long actor, String id) {
        family.requireChild(actor);
        requireRecords().delete(actor, recordId(id));
    }

    private long authorizedSubject(long actor, Long childId) {
        if (childId == null || childId == actor) {
            family.requireChild(actor);
            return actor;
        }
        family.requireLinkedParent(actor, childId);
        return childId;
    }

    private Snapshot snapshot(long actor, long child, LocalDate start, LocalDate end) {
        var sources = new ArrayList<SourceState>();
        var items = new ArrayList<Item>();
        var manual = actor == child ? records.getIfAvailable() : null;
        if (manual != null) load(items, sources, Source.MANUAL, () -> manual.between(child, start, end));
        else if (actor == child) sources.add(new SourceState(Source.MANUAL, "UNAVAILABLE"));
        load(items, sources, Source.ALLOWANCE, () -> allowance.confirmed(child, start, end).stream().map(receipt ->
                new Item("allowance:" + receipt.id(), Kind.ALLOWANCE, "CONFIRMED", Source.ALLOWANCE,
                        receipt.date().toString(), "용돈 받음", Integer.toString(receipt.amountWon()),
                        "KRW", Direction.IN, null, null, null, null)).toList());
        load(items, sources, Source.ALLOWANCE_SCHEDULE, () -> recurring.between(actor, child, start, end).stream().map(row ->
                new Item("allowance:" + row.planId() + ":" + row.dueDate(), Kind.ALLOWANCE_SCHEDULED, row.status().name(),
                        Source.ALLOWANCE_SCHEDULE, row.dueDate().toString(), "정기 용돈", Integer.toString(row.amountWon()),
                        "KRW", Direction.IN, null, null, null, row.planId())).toList());
        load(items, sources, Source.SIMULATION, () -> investments(child, start, end));
        loadLoans(items, sources, child, start, end);
        items.sort(Comparator.comparing(Item::date).thenComparing(Item::id));
        return new Snapshot(items, sources);
    }

    private void loadLoans(List<Item> items, List<SourceState> sources, long child, LocalDate start, LocalDate end) {
        try {
            if (loans.available()) {
                load(items, sources, Source.LOAN, () -> borrowing(child, start, end));
                return;
            }
        } catch (DataAccessException unavailable) {
            // The other calendar sources can still be shown when the loan database is down.
        }
        sources.add(new SourceState(Source.LOAN, "UNAVAILABLE"));
    }

    private static void load(List<Item> items, List<SourceState> states, Source source, Supplier<List<Item>> loader) {
        try {
            items.addAll(loader.get());
            states.add(new SourceState(source, "READY"));
        } catch (DataAccessException unavailable) {
            states.add(new SourceState(source, "UNAVAILABLE"));
        }
    }

    private List<Item> investments(long child, LocalDate start, LocalDate end) {
        var report = simulation.confirmed(child, start.atStartOfDay(SEOUL).toInstant(), end.atStartOfDay(SEOUL).toInstant());
        var result = new ArrayList<Item>();
        for (var fill : report.fills()) {
            boolean buy = fill.side() == Side.BUY;
            result.add(new Item(fill.id(), buy ? Kind.SIM_BUY : Kind.SIM_SELL, "CONFIRMED", Source.SIMULATION,
                    seoulDate(fill.filledAt()), fill.name(), fill.total(), fill.currency().name(),
                    buy ? Direction.OUT : Direction.IN, null, null, null, null));
        }
        for (var exchange : report.exchanges()) {
            result.add(new Item(exchange.id(), Kind.SIM_EXCHANGE, "CONFIRMED", Source.SIMULATION,
                    seoulDate(exchange.createdAt()), "모의 환전", exchange.fromAmount(), exchange.fromCurrency().name(),
                    Direction.EXCHANGE, exchange.toAmount(), exchange.toCurrency().name(), null, null));
        }
        return result;
    }

    private List<Item> borrowing(long child, LocalDate start, LocalDate end) {
        LocalDate today = LocalDate.now(SEOUL);
        return loans.between(child, start, end).stream().map(event -> {
            Kind kind = switch (event.kind()) {
                case DISBURSEMENT -> Kind.LOAN_DISBURSEMENT;
                case REPAYMENT -> Kind.LOAN_REPAYMENT;
                case INSTALLMENT -> Kind.LOAN_INSTALLMENT;
            };
            String title = switch (event.kind()) {
                case DISBURSEMENT -> "대출 지급";
                case REPAYMENT -> "대출 상환";
                case INSTALLMENT -> "상환 예정";
            };
            String state = kind == Kind.LOAN_INSTALLMENT
                    ? (event.date().isBefore(today) ? "OVERDUE" : "PLANNED") : "CONFIRMED";
            Direction direction = kind == Kind.LOAN_DISBURSEMENT ? Direction.IN : Direction.OUT;
            return new Item(event.id(), kind, state, Source.LOAN, event.date().toString(), title,
                    Integer.toString(event.amountWon()), "KRW", direction, null, null, event.loanId(), null);
        }).toList();
    }

    private static String seoulDate(String time) {
        return Instant.parse(time).atZone(SEOUL).toLocalDate().toString();
    }

    private static List<Total> totals(List<Item> items) {
        var grouped = new LinkedHashMap<TotalKey, BigDecimal>();
        for (Item item : items) {
            boolean closedAllowance = item.kind() == Kind.ALLOWANCE_SCHEDULED
                    && ("FAILED".equals(item.state()) || "MISSED".equals(item.state()));
            if (item.direction() != Direction.EXCHANGE && !closedAllowance) {
                grouped.merge(new TotalKey(item.kind(), item.currency()), new BigDecimal(item.amount()), BigDecimal::add);
            }
        }
        return grouped.entrySet().stream().map(entry -> new Total(entry.getKey().kind(), entry.getKey().currency(),
                entry.getValue().stripTrailingZeros().toPlainString())).toList();
    }

    private SpendingRecords requireRecords() {
        var store = records.getIfAvailable();
        if (store == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "직접 기록 기능을 지금 이용할 수 없습니다.");
        }
        return store;
    }

    private static Draft draft(LocalDate date, Integer amount, String note) {
        if (date == null || date.isAfter(LocalDate.now(SEOUL)) || amount == null || amount < 1
                || (note != null && note.length() > 160)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "지출 날짜·금액과 160자 이내의 메모를 확인해주세요.");
        }
        return new Draft(date, amount, note == null ? "" : note.strip());
    }

    private static String recordId(String id) {
        if (!id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "지출 기록 번호를 확인해주세요.");
        }
        return id;
    }

    private record Snapshot(List<Item> items, List<SourceState> sources) {}
    private record TotalKey(Kind kind, String currency) {}
}
