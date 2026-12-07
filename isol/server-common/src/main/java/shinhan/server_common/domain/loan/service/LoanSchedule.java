package shinhan.server_common.domain.loan.service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

final class LoanSchedule {
    private LoanSchedule() {}

    static List<LoanServicingStore.Installment> monthly(int principal, BigDecimal annualRate, int months,
                                                       LocalDate fundingDate) {
        if (principal < 1 || months < 1 || months > 12 || annualRate.signum() < 0
                || annualRate.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("Loan terms are outside supported bounds");
        }
        MathContext precision = MathContext.DECIMAL128;
        BigDecimal rate = annualRate.divide(BigDecimal.valueOf(1200), precision);
        BigDecimal base = BigDecimal.ONE.add(rate, precision);
        BigDecimal factor = base.pow(months, precision);
        BigDecimal amount = BigDecimal.valueOf(principal);
        BigDecimal target = rate.signum() == 0 ? amount.divide(BigDecimal.valueOf(months), precision)
                : amount.multiply(rate, precision).multiply(factor, precision)
                        .divide(factor.subtract(BigDecimal.ONE), precision);
        long fixed = target.setScale(0, RoundingMode.HALF_UP).longValueExact();
        var schedule = new ArrayList<LoanServicingStore.Installment>(months);
        int remaining = principal;
        for (int month = 1; month <= months; month++) {
            int interest = BigDecimal.valueOf(remaining).multiply(rate).setScale(0, RoundingMode.HALF_UP).intValueExact();
            int paidPrincipal = month == months ? remaining : (int) Math.min(remaining, Math.max(0, fixed - interest));
            Math.addExact(paidPrincipal, interest);
            schedule.add(new LoanServicingStore.Installment(month, fundingDate.plusMonths(month), paidPrincipal, interest, 0, 0));
            remaining -= paidPrincipal;
        }
        return List.copyOf(schedule);
    }
}
