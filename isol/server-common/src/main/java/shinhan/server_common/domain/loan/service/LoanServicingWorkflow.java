package shinhan.server_common.domain.loan.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.LoanAccountPayments;
import shinhan.server_common.domain.account.service.LoanAccountPayments.Direction;
import shinhan.server_common.domain.account.service.LoanAccountPayments.Receipt;
import shinhan.server_common.domain.loan.dto.LoanDto;
import shinhan.server_common.domain.loan.entity.Loan;
import shinhan.server_common.domain.loan.repository.LoanRepository;
import shinhan.server_common.domain.loan.service.LoanServicingStore.Contract;
import shinhan.server_common.domain.loan.service.LoanServicingStore.Repayment;
import shinhan.server_common.domain.loan.service.LoanServicingView.Detail;
import shinhan.server_common.domain.loan.service.LoanServicingView.Installment;
import shinhan.server_common.domain.loan.service.LoanServicingView.InstallmentStatus;
import shinhan.server_common.domain.loan.service.LoanServicingView.RepaymentStatus;
import shinhan.server_common.domain.loan.service.LoanServicingView.Status;
import shinhan.server_common.domain.user.repository.ChildManageRepository;
import shinhan.server_common.domain.user.service.FamilyAccess;
import shinhan.server_common.notification.service.RequestNotice;

@Service
public class LoanServicingWorkflow {
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final LoanRepository legacy;
    private final LoanServicingStore store;
    private final FamilyAccess families;
    private final LoanAccountPayments accounts;
    private final ChildManageRepository policies;
    private final boolean enabled;
    private final Clock clock;
    private final TransactionTemplate write;
    private final TransactionTemplate read;

    @Autowired
    LoanServicingWorkflow(LoanRepository legacy, LoanServicingStore store, FamilyAccess families, LoanAccountPayments accounts,
                          ChildManageRepository policies,
                          @Qualifier("loanTransactionManager") PlatformTransactionManager manager,
                          @Value("${isol.loan.servicing.enabled:false}") boolean enabled) {
        this(legacy, store, families, accounts, policies, manager, enabled, Clock.systemUTC());
    }

    LoanServicingWorkflow(LoanRepository legacy, LoanServicingStore store, FamilyAccess families, LoanAccountPayments accounts,
                          ChildManageRepository policies, PlatformTransactionManager manager, boolean enabled, Clock clock) {
        this.legacy = legacy;
        this.store = store;
        this.families = families;
        this.accounts = accounts;
        this.policies = policies;
        this.enabled = enabled;
        this.clock = clock;
        this.write = new TransactionTemplate(manager);
        write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.read = new TransactionTemplate(manager);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        read.setReadOnly(true);
    }

    @Transactional(transactionManager = "loanTransactionManager", propagation = Propagation.MANDATORY)
    public void captureApproval(Loan loan) {
        if (!enabled) return;
        var policy = policies.findByChild(families.requireChild(loan.getChildId()))
                .orElseThrow(() -> conflict("자녀의 대출 한도를 설정해주세요."));
        LoanTerms.checkLimit(loan.getAmount(), policy.getLoanLimit());
        try {
            BigDecimal rate = BigDecimal.valueOf(loan.getInterestRate()).setScale(6, RoundingMode.HALF_UP);
            LoanSchedule.monthly(loan.getAmount(), rate, loan.getPeriod(), LocalDate.now(clock.withZone(SEOUL)));
            store.recordApproval(loan.getId(), loan.getParentId(), loan.getChildId(), loan.getAmount(), loan.getPeriod(), rate);
        } catch (IllegalArgumentException | ArithmeticException invalidTerms) {
            throw conflict("현재 대출 조건으로 상환 일정을 확정할 수 없습니다. 금액·기간·금리를 확인해주세요.");
        }
    }

    public Detail detail(long actor, int loanId) {
        LoanDto loan = loan(loanId);
        requireViewer(actor, loan);
        return detail(actor, loan);
    }

    public List<RequestNotice> pendingFundingNotices(long guardian, List<Long> children) {
        if (!enabled || children.isEmpty()) return List.of();
        return store.pendingFunding(guardian).stream().filter(notice -> children.contains(notice.childId())).toList();
    }

    public int completedCount(long childId) {
        try {
            return store.completedCount(childId);
        } catch (BadSqlGrammarException failure) {
            if (!enabled && LoanServicingStore.missingTable(failure)) return 0;
            throw failure;
        }
    }

    public Detail fund(long actor, int loanId) {
        LoanDto loan = loan(loanId);
        if (loan.getParentId() == null || loan.getParentId() != actor || loan.getChildId() == null) {
            throw forbidden("지정된 보호자가 지급할 수 있습니다.");
        }
        families.requireLinkedParent(actor, loan.getChildId());
        requireEnabled();
        Contract contract = write.execute(transaction -> {
            Contract current = locked(loanId);
            if (current.status() == Status.APPROVED) store.claimFunding(loanId);
            return current;
        });
        if (contract.status() == Status.APPROVED || contract.status() == Status.FUNDING) {
            Receipt receipt = transfer("loan:fund:" + loanId, contract, contract.principalWon(), Direction.FUNDS);
            if (!receipt.accepted()) throw conflict("대출금 지급이 확정되지 않았습니다.");
            LocalDate fundedOn = receipt.occurredAt().atZone(SEOUL).toLocalDate();
            List<LoanServicingStore.Installment> schedule = LoanSchedule.monthly(contract.principalWon(),
                    contract.annualRate(), contract.termMonths(), fundedOn);
            write.executeWithoutResult(transaction -> {
                if (locked(loanId).status() == Status.FUNDING) store.confirmFunding(loanId, receipt, schedule);
            });
        }
        return detail(actor, loan);
    }

    public LoanServicingView.Repayment repay(long actor, int loanId, int installmentId, int amountWon, String key) {
        requireChild(actor, loan(loanId));
        requireEnabled();
        String requestKey = hashKey(key);
        if (installmentId < 1 || amountWon < 1) {
            throw badRequest("회차와 원 단위 납부액을 확인해주세요.");
        }
        RepaymentCommand command = write.execute(transaction -> {
            Contract contract = locked(loanId);
            var replay = store.repaymentByKey(loanId, requestKey);
            if (replay.isPresent()) {
                Repayment prior = replay.get();
                if (prior.installmentId() != installmentId || prior.amountWon() != amountWon) {
                    throw conflict("이미 다른 대출 상환 요청에 사용된 키입니다.");
                }
                return new RepaymentCommand(contract, prior);
            }
            if (contract.status() != Status.ACTIVE) throw conflict("현재 상환할 수 있는 대출이 아닙니다.");
            if (store.hasPendingRepayment(loanId)) throw conflict("확인 중인 상환이 있습니다. 같은 상환을 다시 확인해주세요.");
            var installment = store.installments(loanId).stream().filter(row -> row.remaining() > 0).findFirst()
                    .orElseThrow(() -> conflict("남은 상환 회차가 없습니다."));
            if (installment.id() != installmentId || amountWon > installment.remaining()) {
                throw conflict("가장 먼저 갚을 회차와 남은 납부액을 확인해주세요.");
            }
            int interest = Math.min(amountWon, installment.interestWon() - installment.interestPaidWon());
            Repayment draft = new Repayment(UUID.randomUUID().toString(), installmentId, amountWon, amountWon - interest,
                    interest, RepaymentStatus.PENDING, null);
            store.claimRepayment(loanId, requestKey, draft);
            return new RepaymentCommand(contract, draft);
        });
        return settle(command).view();
    }

    public LoanServicingView.Repayment retryRepayment(long actor, int loanId, String repaymentId) {
        requireChild(actor, loan(loanId));
        requireEnabled();
        validateId(repaymentId);
        RepaymentCommand command = write.execute(transaction -> new RepaymentCommand(locked(loanId), repayment(loanId, repaymentId)));
        return settle(command).view();
    }

    public LoanServicingView.Repayment repayment(long actor, int loanId, String repaymentId) {
        requireViewer(actor, loan(loanId));
        validateId(repaymentId);
        return repayment(loanId, repaymentId).view();
    }

    private Repayment settle(RepaymentCommand command) {
        Repayment repayment = command.repayment();
        if (repayment.status() != RepaymentStatus.PENDING) return repayment;
        int loanId = command.contract().loanId();
        Receipt receipt = transfer("loan:repay:" + repayment.id(), command.contract(), repayment.amountWon(), Direction.REPAYMENT);
        return write.execute(transaction -> {
            locked(loanId);
            Repayment current = repayment(loanId, repayment.id());
            if (current.status() == RepaymentStatus.PENDING) store.confirmRepayment(loanId, current, receipt);
            return repayment(loanId, current.id());
        });
    }

    private Receipt transfer(String operationId, Contract contract, int amount, Direction direction) {
        Receipt receipt = accounts.receipt(operationId, contract.parentId(), direction).orElseGet(() ->
                accounts.transfer(operationId, contract.parentId(), contract.childId(), amount, direction));
        if (receipt == null || (direction == Direction.FUNDS && !receipt.accepted())
                || receipt.amountWon() != amount || receipt.occurredAt() == null
                || receipt.id() == null || receipt.id().isBlank() || receipt.id().length() > 128) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "계좌에서 대출 거래 결과를 확인 중입니다.");
        }
        return receipt;
    }

    private Detail detail(long actor, LoanDto loan) {
        try {
            return read.execute(transaction -> store.find(loan.getId(), false).map(contract -> {
                var installments = store.installments(loan.getId());
                var repayments = store.repayments(loan.getId());
                LocalDate today = LocalDate.now(clock.withZone(SEOUL));
                boolean canFund = enabled && contract.parentId() == actor
                        && (contract.status() == Status.APPROVED || contract.status() == Status.FUNDING);
                boolean canRepay = enabled && contract.childId() == actor && contract.status() == Status.ACTIVE
                        && repayments.stream().noneMatch(repayment -> repayment.status() == RepaymentStatus.PENDING);
                int remaining = installments.stream().mapToInt(row -> row.principalWon() - row.principalPaidWon()).sum();
                return new Detail(loan.getId(), enabled, canFund, canRepay, contract.status(), contract.principalWon(),
                        remaining, contract.fundedAt() == null ? null : contract.fundedAt().toString(),
                        installments.stream().map(row -> installmentView(row, today)).toList(),
                        repayments.stream().map(Repayment::view).toList(), contract.annualRate(), contract.termMonths());
            }).orElseGet(() -> legacyDetail(loan)));
        } catch (BadSqlGrammarException failure) {
            if (!enabled && LoanServicingStore.missingTable(failure)) return legacyDetail(loan);
            throw failure;
        }
    }

    private Detail legacyDetail(LoanDto loan) {
        Status status = switch (loan.getStatus()) {
            case 1 -> Status.REQUESTED;
            case 5 -> Status.REJECTED;
            default -> Status.LEGACY;
        };
        BigDecimal rate = Double.isFinite(loan.getInterestRate()) ? BigDecimal.valueOf(loan.getInterestRate()) : null;
        return new Detail(loan.getId(), enabled, false, false, status, loan.getAmount(), 0, null, List.of(), List.of(), rate,
                loan.getPeriod());
    }

    private static Installment installmentView(LoanServicingStore.Installment row, LocalDate today) {
        InstallmentStatus state = InstallmentStatus.UPCOMING;
        if (row.remaining() == 0) state = InstallmentStatus.PAID;
        else if (row.dueDate().isBefore(today)) state = InstallmentStatus.OVERDUE;
        else if (row.dueDate().isEqual(today)) state = InstallmentStatus.DUE;
        return new Installment(row.id(), row.dueDate().toString(), row.principalWon(), row.interestWon(),
                row.amount(), row.remaining(), state);
    }

    private LoanDto loan(int id) {
        if (id < 1) throw missing("대출 신청을 찾을 수 없습니다.");
        LoanDto result = legacy.findLoanById(id);
        if (result == null) throw missing("대출 신청을 찾을 수 없습니다.");
        return result;
    }

    private Contract locked(int id) {
        return store.find(id, true).orElseThrow(() -> conflict("지급과 상환을 이용할 수 있는 대출이 아닙니다."));
    }

    private Repayment repayment(int loanId, String repaymentId) {
        return store.repaymentById(loanId, repaymentId).orElseThrow(() -> missing("상환 기록을 찾을 수 없습니다."));
    }

    private void requireViewer(long actor, LoanDto loan) {
        if (loan.getChildId() == null) throw missing("대출 신청을 찾을 수 없습니다.");
        if (loan.getChildId() == actor) families.requireChild(actor);
        else families.requireLinkedParent(actor, loan.getChildId());
    }

    private void requireChild(long actor, LoanDto loan) {
        if (loan.getChildId() == null || loan.getChildId() != actor) throw forbidden("대출을 받은 자녀만 상환할 수 있습니다.");
        families.requireChild(actor);
    }

    private void requireEnabled() {
        if (!enabled) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "대출 지급과 상환이 현재 활성화되지 않았습니다.");
    }

    private static void validateId(String id) {
        if (id == null || !id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            throw badRequest("상환 기록 번호를 확인해주세요.");
        }
    }

    private static String hashKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) throw badRequest("올바른 Idempotency-Key가 필요합니다.");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private static ResponseStatusException conflict(String reason) { return new ResponseStatusException(HttpStatus.CONFLICT, reason); }
    private static ResponseStatusException badRequest(String reason) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason); }
    private static ResponseStatusException forbidden(String reason) { return new ResponseStatusException(HttpStatus.FORBIDDEN, reason); }
    private static ResponseStatusException missing(String reason) { return new ResponseStatusException(HttpStatus.NOT_FOUND, reason); }

    private record RepaymentCommand(Contract contract, Repayment repayment) {}
}
