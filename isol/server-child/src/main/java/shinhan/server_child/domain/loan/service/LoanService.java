package shinhan.server_child.domain.loan.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_child.domain.user.service.UserService;
import shinhan.server_common.domain.loan.dto.LoanDto;
import shinhan.server_common.domain.loan.entity.Loan;
import shinhan.server_common.domain.loan.repository.LoanRepository;
import shinhan.server_common.domain.loan.service.LoanServicingWorkflow;
import shinhan.server_common.domain.loan.service.LoanTerms;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.security.dto.UserInfoResponse;
import shinhan.server_common.notification.service.RequestNotice;
import shinhan.server_common.notification.service.RequestNotificationWriter;

import java.util.List;


@Service
public class LoanService {

    private final LoanRepository loanRepository;
    private final UserService userService;
    private final JwtService jwtService;
    private final LoanServicingWorkflow servicing;
    private final RequestNotificationWriter notifications;

    public LoanService(LoanRepository loanRepository, UserService userService,
                       JwtService jwtService, LoanServicingWorkflow servicing, RequestNotificationWriter notifications) {
        this.loanRepository = loanRepository;
        this.userService = userService;
        this.jwtService = jwtService;
        this.servicing = servicing;
        this.notifications = notifications;
    }

    public List<LoanDto> getLoanByChildId(Long childId) {
        return loanRepository.findByChildID(childId);
    }

    @Transactional("loanTransactionManager")
    public void saveLoan(LoanDto loanDto) throws AuthException {

        UserInfoResponse userInfoResponse = jwtService.getUserInfo();

        long childId = userInfoResponse.getSn();

        if (loanDto.getParentId() == null || loanDto.getPeriod() < 1 || loanDto.getPeriod() > 12
                || loanDto.getAmount() < 1 || loanDto.getTitle() == null || loanDto.getTitle().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "보호자, 대출 금액, 기간과 제목을 확인해주세요.");
        }

        loanDto.setChildId(childId);
        Long parentId = loanDto.getParentId();
        loanDto.setParentName(userService.getParentsAlias(childId, parentId));

        var policy = userService.getChildManage(childId);
        LoanTerms.checkLimit(loanDto.getAmount(), policy.getLoanLimit());
        long childScore = userService.getScore(childId) + 5L * findCompleteLoanCount(childId);
        int adjustment = childScore <= 19 ? 2 : childScore <= 39 ? 1 : childScore <= 59 ? 0 : childScore <= 79 ? -1 : -2;
        double interestRate = Math.max(policy.getBaseRate() + adjustment, 0);
        loanDto.setInterestRate(interestRate);

        loanDto.setStatus(1);
        Loan loan = loanRepository.save(new Loan(loanDto));
        notifications.afterCommit(new RequestNotice(RequestNotice.Type.LOAN_REQUEST, Integer.toString(loan.getId()),
                childId, parentId, RequestNotice.seoulTime(loan.getCreateDate().toInstant())));
    }

    public LoanDto findOne(long actor, int loanId) {
        LoanDto loan = loanRepository.findLoanById(loanId);
        if (loan == null || loan.getChildId() == null || loan.getChildId() != actor) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "대출 신청을 찾을 수 없습니다.");
        }
        return loan;
    }

    public int findCompleteLoanCount(Long childId) {
        return servicing.completedCount(childId);
    }


}
