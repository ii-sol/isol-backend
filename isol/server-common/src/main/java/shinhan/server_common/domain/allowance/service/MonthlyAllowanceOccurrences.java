package shinhan.server_common.domain.allowance.service;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.AccountPayments;
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;
import shinhan.server_common.domain.allowance.entity.MonthlyAllowance;
import shinhan.server_common.domain.allowance.repository.MonthlyAllowanceRepository;
import shinhan.server_common.domain.allowance.service.MonthlyOccurrenceStore.Row;
import shinhan.server_common.domain.user.service.FamilyAccess;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.exception.ErrorCode;
import shinhan.server_common.global.utils.scheduler.SchedulerUtils;

@Service
public class MonthlyAllowanceOccurrences {
    private static final int ACTIVE = 3;
    private static final int COMPLETE = 4;
    private static final int CANCELLED = 5;
    private static final int MAX_MONTHS = 12;
    private static final ZoneId SEOUL = ZoneId.of(SchedulerUtils.SEOUL);

    private final MonthlyAllowanceRepository plans;
    private final MonthlyOccurrenceStore store;
    private final FamilyAccess access;
    private final AccountPayments accounts;
    private final SchedulerUtils schedule;
    private final TransactionTemplate transaction;

    MonthlyAllowanceOccurrences(MonthlyAllowanceRepository plans, MonthlyOccurrenceStore store, FamilyAccess access,
            AccountPayments accounts, SchedulerUtils schedule,
            @Qualifier("allowanceTransactionManager") PlatformTransactionManager manager) {
        this.plans = plans;
        this.store = store;
        this.access = access;
        this.accounts = accounts;
        this.schedule = schedule;
        this.transaction = new TransactionTemplate(manager);
    }

    public List<Plan> list(long actor, Long childId, int page, int size) {
        if (page < 0 || size < 1 || size > 50) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "조회 범위를 확인해주세요.");
        }
        var limit = PageRequest.of(page, size);
        if (childId == null || childId == actor) {
            access.requireChild(actor);
            return plans.findByChildSerialNumberOrderByIdDesc(actor, limit).stream().map(this::viewPlan).toList();
        }
        access.requireLinkedParent(actor, childId);
        return plans.findByChildSerialNumberAndParentsSerialNumberOrderByIdDesc(childId, actor, limit)
                .stream().map(this::viewPlan).toList();
    }

    public Detail detail(long actor, int planId) {
        var plan = plans.findById(planId).orElseThrow(MonthlyAllowanceOccurrences::missing);
        long child = plan.getChildSerialNumber();
        long parent = plan.getParentsSerialNumber();
        if (actor == child) {
            access.requireChild(actor);
        } else if (actor == parent) {
            access.requireLinkedParent(actor, child);
        } else {
            throw missing();
        }
        return new Detail(planId, child, parent, store.plan(planId).stream().map(row -> project(row,
                Objects.equals(plan.getStatus(), CANCELLED))).toList());
    }

    public List<Occurrence> between(long actorId, long childId, LocalDate startInclusive, LocalDate endExclusive) {
        if (!startInclusive.isBefore(endExclusive) || endExclusive.isAfter(startInclusive.plusDays(93))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "조회 범위를 확인해주세요.");
        }
        Long parent = null;
        if (actorId == childId) {
            access.requireChild(actorId);
        } else {
            access.requireLinkedParent(actorId, childId);
            parent = actorId;
        }
        if (schedule.paymentCutover().isEmpty()) {
            return List.of();
        }
        return store.between(childId, parent, startInclusive, endExclusive).stream().map(row -> project(row, false))
                .filter(row -> row.status() != Status.PAID && row.status() != Status.CANCELLED).toList();
    }

    /** Called while the allowance transaction owns the agreement row. */
    public void synchronize(MonthlyAllowance plan) {
        var cutover = schedule.paymentCutover();
        if (cutover.isEmpty() || plan.getCreateDate().isBefore(cutover.get())) {
            return;
        }

        var now = schedule.now();
        var today = now.toLocalDate();
        var started = plan.getCreateDate().toLocalDate();
        var ends = plan.getDueDate().toLocalDate();
        var existing = new HashMap<LocalDate, Row>();
        store.plan(plan.getId()).forEach(row -> existing.put(row.dueDate(), row));
        int count = Math.min(schedule.monthsBetween(started, ends), MAX_MONTHS);
        for (int offset = 1; offset <= count; offset++) {
            var due = started.plusMonths(offset);
            if (!due.isAfter(ends)) {
                synchronizeDate(plan, existing.remove(due), due, now);
            }
        }
        existing.values().stream().filter(row -> row.dueDate().isAfter(today) && row.status() == Status.SCHEDULED)
                .forEach(row -> store.update(change(row, Status.CANCELLED, false, null, now)));
    }

    private void synchronizeDate(MonthlyAllowance plan, Row row, LocalDate due, LocalDateTime now) {
        boolean active = Objects.equals(plan.getStatus(), ACTIVE);
        boolean future = due.isAfter(now.toLocalDate());
        Status desired = !active && future ? Status.CANCELLED : Status.SCHEDULED;
        if (row == null) {
            store.insert(new Row(plan.getId(), due, plan.getParentsSerialNumber(), plan.getChildSerialNumber(),
                    plan.getPrice(), desired, false, timestamp(now), null, null));
        } else if (future && (row.status() == Status.SCHEDULED || row.status() == Status.CANCELLED)
                && (row.status() != desired || row.amount() != plan.getPrice())) {
            store.update(new Row(row.planId(), due, row.parentId(), row.childId(), plan.getPrice(), desired, false,
                    timestamp(now), null, null));
        }
    }

    /** Uses confirmed ledger receipts for old dates and prepares fresh work only during its Seoul due day. */
    public void run(int planId) {
        LocalDate due = transaction.execute(tx -> prepare(planId));
        if (due != null) {
            transaction.executeWithoutResult(tx -> post(planId, due));
        }
    }

    public List<Integer> work() {
        var cutoff = schedule.paymentCutover();
        if (cutoff.isEmpty()) {
            return List.of();
        }
        var now = schedule.now();
        var until = schedule.isPaymentWindow(now) ? now.toLocalDate() : now.toLocalDate().minusDays(1);
        var candidates = new LinkedHashSet<>(store.work(until));
        candidates.addAll(store.uninitialized(cutoff.get()));
        return List.copyOf(candidates);
    }

    private LocalDate prepare(int planId) {
        var plan = plans.findLockedById(planId).orElse(null);
        var cutoff = schedule.paymentCutover();
        if (plan == null || cutoff.isEmpty() || plan.getCreateDate().isBefore(cutoff.get())) {
            return null;
        }
        synchronize(plan);
        var now = schedule.now();
        var today = now.toLocalDate();
        LocalDate next = null;
        for (Row row : store.plan(planId)) {
            if (!pending(row.status()) || row.dueDate().isAfter(today)) {
                continue;
            }
            if (row.dueDate().isBefore(today)) {
                reconcilePast(plan, row, now);
            } else if (!Objects.equals(plan.getStatus(), ACTIVE)) {
                var confirmed = confirmed(row);
                var result = change(row, confirmed == null ? Status.CANCELLED : Status.PAID, row.attempted(), confirmed, now);
                store.update(result);
            } else if (schedule.isPaymentWindow(now)) {
                if (row.status() != Status.PROCESSING) {
                    store.update(change(row, Status.PROCESSING, row.attempted(), null, now));
                }
                next = today;
            }
        }
        return next;
    }

    private void post(int planId, LocalDate due) {
        var plan = plans.findLockedById(planId).orElse(null);
        if (plan == null) return;
        var row = store.plan(planId).stream().filter(item -> item.dueDate().equals(due)).findFirst().orElseThrow();
        if (row.status() != Status.PROCESSING) return;

        var now = schedule.now();
        if (due.isBefore(now.toLocalDate())) {
            reconcilePast(plan, row, now);
            return;
        }
        Receipt receipt;
        try {
            receipt = confirmed(row);
            if (receipt == null) {
                now = schedule.now();
                if (schedule.paymentCutover().isEmpty() || !due.equals(now.toLocalDate())
                        || !schedule.isPaymentWindow(now)) return;
                if (!Objects.equals(plan.getStatus(), ACTIVE)) {
                    store.update(change(row, Status.CANCELLED, row.attempted(), null, now));
                    return;
                }
                receipt = requireSuccessful(accounts.payoutOn(key(row), row.parentId(), row.childId(), row.amount(), row.dueDate()));
            }
        } catch (CustomException error) {
            var state = error.getErrorCode() == ErrorCode.INSUFFICIENT_BALANCE ? Status.RETRYABLE : Status.FAILED;
            store.update(change(row, state, true, null, schedule.now()));
            return;
        } catch (ResponseStatusException error) {
            var state = error.getStatusCode().is4xxClientError() ? Status.FAILED : Status.RETRYABLE;
            store.update(change(row, state, true, null, schedule.now()));
            return;
        }
        settle(plan, row, receipt, schedule.now());
    }

    private void reconcilePast(MonthlyAllowance plan, Row row, LocalDateTime now) {
        var receipt = confirmed(row);
        if (receipt != null) {
            settle(plan, row, receipt, now);
        } else if (pastObservationWindow(row, now)) {
            var status = row.attempted() || row.status() == Status.PROCESSING ? Status.FAILED : Status.MISSED;
            store.update(change(row, status, row.attempted(), null, now));
        }
    }

    private void settle(MonthlyAllowance plan, Row row, Receipt receipt, LocalDateTime now) {
        store.update(change(row, Status.PAID, true, receipt, now));
        if (Objects.equals(plan.getStatus(), ACTIVE) && plan.getDueDate().toLocalDate().equals(row.dueDate())) {
            plan.changeStatus(COMPLETE);
        }
    }

    private Occurrence project(Row row, boolean planCancelled) {
        var now = schedule.now();
        boolean dueOrPast = !row.dueDate().isAfter(now.toLocalDate());
        if (dueOrPast && (pending(row.status()) || row.status() == Status.FAILED || row.status() == Status.MISSED)) {
            try {
                var receipt = confirmed(row);
                if (receipt != null) {
                    var paidAt = LocalDateTime.ofInstant(Instant.parse(receipt.createdAt()), SEOUL);
                    return view(change(row, Status.PAID, true, receipt, paidAt));
                }
                if (pending(row.status()) && pastObservationWindow(row, now)) {
                    var status = row.attempted() || row.status() == Status.PROCESSING ? Status.FAILED : Status.MISSED;
                    return view(change(row, status, row.attempted(), null, closesAt(row)));
                }
            } catch (RuntimeException unavailable) {
                return view(row);
            }
        }
        if (planCancelled && !row.dueDate().isBefore(now.toLocalDate()) && row.status() == Status.SCHEDULED) {
            return new Occurrence(row.planId(), row.childId(), row.parentId(), row.dueDate(),
                    scheduledAt(row), row.amount(), Status.CANCELLED, Instant.ofEpochMilli(row.updatedAt()).toString(),
                    row.receiptId(), row.paidAt());
        }
        return view(row);
    }

    private Receipt confirmed(Row row) {
        return accounts.payoutReceipt(key(row), row.parentId()).map(MonthlyAllowanceOccurrences::requireSuccessful)
                .orElse(null);
    }

    private static Receipt requireSuccessful(Receipt receipt) {
        if (receipt == null || !"SUCCEEDED".equals(receipt.status())) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "원장 지급 결과를 확인하지 못했어요.");
        }
        return receipt;
    }

    private static boolean pastObservationWindow(Row row, LocalDateTime now) {
        return !now.isBefore(closesAt(row));
    }

    private static LocalDateTime closesAt(Row row) {
        // The account writer permits fresh debits only on the due date. A short observation window lets its transaction commit.
        return row.dueDate().plusDays(1).atStartOfDay().plusMinutes(5);
    }

    private static boolean pending(Status status) {
        return status == Status.SCHEDULED || status == Status.PROCESSING || status == Status.RETRYABLE;
    }

    private static Row change(Row row, Status status, boolean attempted, Receipt receipt, LocalDateTime now) {
        int amount = receipt == null ? row.amount() : receipt.amountWon();
        return new Row(row.planId(), row.dueDate(), row.parentId(), row.childId(), amount, status, attempted,
                timestamp(now), receipt == null ? null : receipt.id(), receipt == null ? null : receipt.createdAt());
    }

    private static String key(Row row) {
        return "allowance:monthly:" + row.planId() + ":" + row.dueDate();
    }

    private static long timestamp(LocalDateTime now) {
        return now.atZone(SEOUL).toInstant().toEpochMilli();
    }

    private static Occurrence view(Row row) {
        return new Occurrence(row.planId(), row.childId(), row.parentId(), row.dueDate(),
                scheduledAt(row), row.amount(), row.status(),
                Instant.ofEpochMilli(row.updatedAt()).toString(), row.receiptId(), row.paidAt());
    }

    private static String scheduledAt(Row row) {
        return row.dueDate().atTime(13, 0).atZone(SEOUL).toInstant().toString();
    }

    private Plan viewPlan(MonthlyAllowance plan) {
        String state = switch (plan.getStatus()) {
            case CANCELLED -> "CANCELLED";
            case COMPLETE -> "COMPLETED";
            default -> plan.getDueDate().toLocalDate().isBefore(schedule.now().toLocalDate()) ? "COMPLETED" : "ACTIVE";
        };
        return new Plan(plan.getId(), plan.getChildSerialNumber(), plan.getParentsSerialNumber(), plan.getPrice(),
                state, plan.getCreateDate().atZone(SEOUL).toInstant().toString(), plan.getDueDate().toLocalDate());
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "정기 용돈 약정을 찾을 수 없어요.");
    }

    public enum Status { SCHEDULED, PROCESSING, PAID, RETRYABLE, FAILED, MISSED, CANCELLED }

    public record Occurrence(int planId, long childId, long parentId,
                             @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate dueDate, String scheduledAt,
                             int amountWon, Status status, String updatedAt, String receiptId, String paidAt) {}
    public record Plan(int planId, long childId, long parentId, int amountWon, String status, String createdAt,
                       @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate endsOn) {}
    public record Detail(int planId, long childId, long parentId, List<Occurrence> occurrences) {}
}
