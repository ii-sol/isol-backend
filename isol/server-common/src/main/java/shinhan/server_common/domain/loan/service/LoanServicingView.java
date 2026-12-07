package shinhan.server_common.domain.loan.service;

import java.math.BigDecimal;
import java.util.List;

public final class LoanServicingView {
    private LoanServicingView() {}

    public enum Status { REQUESTED, APPROVED, FUNDING, ACTIVE, REPAID, REJECTED, LEGACY }

    public enum InstallmentStatus { UPCOMING, DUE, OVERDUE, PAID }

    public enum RepaymentStatus { PENDING, CONFIRMED, DECLINED }

    public record Detail(int id, boolean enabled, boolean canFund, boolean canRepay, Status status,
                         int principalWon, int remainingPrincipalWon, String fundedAt,
                         List<Installment> installments, List<Repayment> repayments,
                         BigDecimal annualRate, int termMonths) {}

    public record Installment(int id, String dueDate, int principalWon, int interestWon,
                              int amountWon, int remainingWon, InstallmentStatus status) {}

    public record Repayment(String id, int installmentId, int amountWon, int principalWon, int interestWon,
                            RepaymentStatus status, String occurredAt) {}
}
