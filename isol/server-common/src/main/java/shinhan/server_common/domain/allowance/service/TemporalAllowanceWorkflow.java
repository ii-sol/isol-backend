package shinhan.server_common.domain.allowance.service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.AccountPayments;
import shinhan.server_common.domain.allowance.entity.TemporalAllowance;
import shinhan.server_common.domain.allowance.repository.TemporalAllowanceRepository;
import shinhan.server_common.domain.user.service.FamilyAccess;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.notification.service.RequestNotice;
import shinhan.server_common.notification.service.RequestNotificationWriter;

@Service
public class TemporalAllowanceWorkflow {
    public static final int REQUESTED = 1;
    public static final int PAID = 4;
    public static final int REJECTED = 5;
    public static final int CANCELLED = 6;
    public static final int PAYMENT_PENDING = 7;
    public static final int PAYMENT_FAILED = 8;
    private static final int ALLOWANCE_MESSAGE = 3;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final TemporalAllowanceRepository requests;
    private final FamilyAccess access;
    private final AccountPayments accounts;
    private final AllowanceRequestKeys requestKeys;
    private final RequestNotificationWriter notifications;
    private final TransactionTemplate transactions;

    public TemporalAllowanceWorkflow(TemporalAllowanceRepository requests, FamilyAccess access, AccountPayments accounts,
            AllowanceRequestKeys requestKeys, RequestNotificationWriter notifications,
            @Qualifier("allowanceTransactionManager") PlatformTransactionManager manager) {
        this.requests = requests;
        this.access = access;
        this.accounts = accounts;
        this.requestKeys = requestKeys;
        this.notifications = notifications;
        this.transactions = new TransactionTemplate(manager);
    }

    public Result request(long childId, long parentId, String message, Integer amountWon) {
        return view(saveNewRequest(draft(childId, parentId, message, amountWon)));
    }

    public Result requestOnce(long childId, long parentId, String message, Integer amountWon, String key) {
        TemporalAllowance row = draft(childId, parentId, message, amountWon);
        String payload = parentId + ":" + amountWon + ":" + row.getContent();
        return transactions.execute(transaction -> {
            int id = requestKeys.once(childId, key, payload, () -> saveNewRequest(row).getId());
            return view(requests.findById(id).orElseThrow(TemporalAllowanceWorkflow::missing));
        });
    }

    private TemporalAllowance saveNewRequest(TemporalAllowance draft) {
        TemporalAllowance row = requests.save(draft);
        notifications.afterCommit(new RequestNotice(RequestNotice.Type.ALLOWANCE_REQUEST, row.getId().toString(),
                row.getChildSerialNumber(), row.getParentsSerialNumber(), row.getCreateDate()));
        return row;
    }

    private TemporalAllowance draft(long childId, long parentId, String message, Integer amountWon) {
        access.requireLinkedParent(parentId, childId);
        if (amountWon == null || amountWon <= 0 || message == null || message.isBlank() || message.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "신청할 금액과 200자 이내의 이유를 확인해주세요.");
        }
        return new TemporalAllowance(parentId, childId, message.strip(), amountWon,
                LocalDateTime.now(SEOUL), null, REQUESTED);
    }

    public Result cancel(long actor, int id) {
        return transactions.execute(transaction -> {
            TemporalAllowance row = locked(id);
            access.requireChild(actor);
            if (row.getChildSerialNumber() != actor) throw missing();
            if (row.getStatus() != REQUESTED && row.getStatus() != CANCELLED) throw settled();
            row.setStatus(CANCELLED);
            return view(row);
        });
    }

    public Result decide(long actor, int id, boolean approve) {
        Result claimed = transactions.execute(transaction -> {
            TemporalAllowance row = locked(id);
            if (row.getParentsSerialNumber() != actor) throw missing();
            access.requireLinkedParent(actor, row.getChildSerialNumber());
            int status = row.getStatus();
            if ((approve && status == PAID) || (!approve && status == REJECTED)) return view(row);
            if (status == REQUESTED || (approve && status == PAYMENT_FAILED)) {
                row.setStatus(approve ? PAYMENT_PENDING : REJECTED);
            } else if (!approve || status != PAYMENT_PENDING) {
                throw settled();
            }
            return view(row);
        });
        return claimed.status() == PAYMENT_PENDING ? pay(claimed) : claimed;
    }

    private Result pay(Result request) {
        String payoutId = "allowance:temporal:" + request.id();
        try {
            if (accounts.payoutReceipt(payoutId, request.parentId()).isEmpty()) {
                access.requireLinkedParent(request.parentId(), request.childId());
                accounts.payout(payoutId, request.parentId(), request.childId(), request.amountWon(), ALLOWANCE_MESSAGE);
            }
        } catch (CustomException reason) {
            completePayment(request.id(), PAYMENT_FAILED);
            throw reason;
        } catch (ResponseStatusException reason) {
            if (reason.getStatusCode().is4xxClientError() && reason.getStatusCode().value() != 429) {
                completePayment(request.id(), PAYMENT_FAILED);
            }
            throw reason;
        }
        return completePayment(request.id(), PAID);
    }

    List<Result> pendingPayments() {
        return requests.findTop50ByStatusOrderByIdAsc(PAYMENT_PENDING).stream().map(this::view).toList();
    }

    void reconcilePayment(Result pending) {
        pay(pending);
    }

    private Result completePayment(int id, int status) {
        return transactions.execute(transaction -> {
            TemporalAllowance row = locked(id);
            if (row.getStatus() == PAYMENT_PENDING || (status == PAID && row.getStatus() == PAYMENT_FAILED)) {
                row.setStatus(status);
            }
            return view(row);
        });
    }

    public Result detail(long actor, int id) {
        TemporalAllowance row = requests.findById(id).orElseThrow(TemporalAllowanceWorkflow::missing);
        if (row.getChildSerialNumber() == actor) {
            access.requireChild(actor);
        } else if (row.getParentsSerialNumber() == actor) {
            access.requireLinkedParent(actor, row.getChildSerialNumber());
        } else {
            throw missing();
        }
        return view(row);
    }

    public List<Result> activity(long actor, Long childId, int page, int size) {
        if (page < 0 || size < 1 || size > 50) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "조회 범위를 확인해주세요.");
        }
        PageRequest pagination = PageRequest.of(page, size);
        if (childId == null || childId == actor) {
            access.requireChild(actor);
            return requests.findByChildSerialNumberOrderByIdDesc(actor, pagination).stream().map(this::view).toList();
        }
        access.requireLinkedParent(actor, childId);
        return requests.findParentInbox(childId, actor, pagination)
                .stream().map(this::view).toList();
    }

    private TemporalAllowance locked(int id) {
        return requests.findLocked(id).orElseThrow(TemporalAllowanceWorkflow::missing);
    }

    private Result view(TemporalAllowance row) {
        return new Result(row.getId(), row.getChildSerialNumber(), row.getParentsSerialNumber(), row.getPrice(),
                row.getContent(), row.getStatus(), timestamp(row.getCreateDate()), timestamp(row.getDueDate()));
    }

    private static String timestamp(LocalDateTime value) {
        return value == null ? null : value.atZone(SEOUL).toOffsetDateTime().toString();
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "용돈 요청을 찾을 수 없습니다.");
    }

    private static ResponseStatusException settled() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "용돈 요청이 이미 처리 중이거나 완료됐습니다.");
    }

    public record Result(int id, long childId, long parentId, int amountWon, String message, int status,
                         String createdAt, String dueAt) {}
}
