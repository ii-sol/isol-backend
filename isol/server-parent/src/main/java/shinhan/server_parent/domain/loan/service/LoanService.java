package shinhan.server_parent.domain.loan.service;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.loan.dto.LoanDto;
import shinhan.server_common.domain.loan.repository.LoanRepository;
import shinhan.server_common.domain.loan.service.LoanServicingWorkflow;
import shinhan.server_common.domain.user.service.FamilyAccess;

@Service
public class LoanService {

    private final LoanRepository loanRepository;
    private final FamilyAccess familyAccess;
    private final LoanServicingWorkflow servicing;

    public LoanService(LoanRepository loanRepository, FamilyAccess familyAccess, LoanServicingWorkflow servicing) {
        this.loanRepository = loanRepository;
        this.familyAccess = familyAccess;
        this.servicing = servicing;
    }

    public List<LoanDto> getLoanByChildId(long actor, long childId) {
        familyAccess.requireLinkedParent(actor, childId);
        return loanRepository.findByChildID(childId);
    }

    @Transactional("loanTransactionManager")
    public void decideLoan(long actor, int loanId, boolean approved) {
        var loan = loanRepository.findDecisionTarget(loanId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "대출 신청을 찾을 수 없습니다."));
        if (loan.getParentId() == null || loan.getParentId() != actor || loan.getChildId() == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "지정된 보호자가 처리할 수 있습니다.");
        }
        familyAccess.requireLinkedParent(actor, loan.getChildId());
        int status = approved ? 3 : 5;
        if (loan.getStatus() == status) return;
        if (loanRepository.decidePendingLoan(loanId, actor, status) == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리된 대출 신청입니다.");
        }
        if (approved) servicing.captureApproval(loan);
    }

    public LoanDto findOne(long actor, int loanId) {
        LoanDto loan = loanRepository.findLoanById(loanId);
        if (loan == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "대출 신청을 찾을 수 없습니다.");
        familyAccess.requireLinkedParent(actor, loan.getChildId());
        return loan;
    }
}
