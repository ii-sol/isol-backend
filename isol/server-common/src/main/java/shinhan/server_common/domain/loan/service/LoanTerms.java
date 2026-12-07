package shinhan.server_common.domain.loan.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class LoanTerms {
    private LoanTerms() {}

    public static void checkLimit(int amountWon, int loanLimitManwon) {
        if (amountWon > loanLimitManwon * 10_000L) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "보호자가 설정한 대출 한도를 초과했습니다.");
        }
    }
}
