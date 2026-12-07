package shinhan.server_child.domain.loan.controller;


import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import shinhan.server_child.domain.loan.service.LoanService;
import shinhan.server_child.domain.user.service.UserService;
import shinhan.server_common.domain.loan.dto.LoanDto;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.security.dto.UserInfoResponse;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.global.utils.ApiUtils.ApiResult;

import java.util.List;
import java.util.NoSuchElementException;

@Slf4j
@RestController
@RequestMapping("/api")
public class LoanController {

    private final LoanService loanService;
    private final JwtService jwtService;
    private final UserService userService;

    public LoanController(LoanService loanService, JwtService jwtService, UserService userService) {
        this.loanService = loanService;
        this.jwtService = jwtService;
        this.userService = userService;
    }

    @GetMapping("/loan")
    public ApiUtils.ApiResult<List<LoanDto>> getChildLoan() throws AuthException {
        long childId = jwtService.getUserInfo().getSn();
        List<LoanDto> loans = loanService.getLoanByChildId(childId);
        loans.forEach(this::setParentLabel);
        return ApiUtils.success(loans);
    }

    @PostMapping("/child/loan/create")
    public ApiUtils.ApiResult<String> createChildLoan(@RequestBody LoanDto loan) throws AuthException {

        UserInfoResponse userInfoResponse = jwtService.getUserInfo();

        String childName = userInfoResponse.getName();
        long ChildId = userInfoResponse.getSn();
        loan.setChildId(ChildId);
        loan.setChildName(childName);

        loan.setStatus(1);

        loanService.saveLoan(loan);

        return ApiUtils.success("Loan created successfully");
    }


    @GetMapping("/loan/detail/{loanId}")
    public ApiResult<LoanDto> getChildLoan(@PathVariable int loanId) throws AuthException {
        LoanDto loanDto = loanService.findOne(jwtService.getUserInfo().getSn(), loanId);
        setParentLabel(loanDto);
        return ApiUtils.success(loanDto);
    }

    private void setParentLabel(LoanDto loan) {
        if (loan.getParentId() != null) {
            try {
                loan.setParentName(userService.getParentsAlias(loan.getChildId(), loan.getParentId()));
                return;
            } catch (NoSuchElementException unlinked) {
                // A child's contract remains visible if its originally designated parent is unlinked.
            }
        }
        loan.setParentName("이전 보호자");
    }

    @GetMapping("/loan/credit")
    public ApiResult<Integer> getChildCredit() throws AuthException {

        long childId = jwtService.getUserInfo().getSn();

        int childScore = userService.getChild(childId).getScore();

        return ApiUtils.success(childScore);
    }
}
