package shinhan.server_parent.domain.invest.controller;


import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.entity.Account;
import shinhan.server_common.domain.invest.dto.InvestProposalDetailResponse;
import shinhan.server_common.domain.invest.dto.InvestProposalHistoryResponse;
import shinhan.server_common.domain.invest.dto.InvestStockRequest;
import shinhan.server_common.domain.invest.dto.StockFindDetailResponse;
import shinhan.server_common.domain.invest.entity.InvestProposal;
import shinhan.server_common.domain.invest.entity.InvestProposalResponse;
import shinhan.server_common.domain.invest.service.InvestProposalService;
import shinhan.server_common.domain.invest.service.InvestService;
import shinhan.server_common.domain.invest.service.StockService;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.exception.ErrorCode;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.security.dto.FamilyInfoResponse;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.global.utils.ApiUtils.ApiResult;
import shinhan.server_common.global.utils.account.AccountUtils;
import shinhan.server_common.domain.invest.dto.ResponseInvestProposal;
import shinhan.server_parent.domain.invest.service.InvestProposalServiceParent;
import shinhan.server_parent.domain.user.service.UserService;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@RestController
@RequestMapping("/api/proposal")
public class ProposalController {

    InvestProposalService investProposalService;
    UserService userService;
    StockService stockService;
    JwtService jwtService;
    InvestProposalServiceParent investProposalServiceParent;
    InvestService investService;
    AccountUtils accountUtils;

    @Autowired
    ProposalController(InvestProposalService investProposalService, UserService userService,
        JwtService jwtService, StockService stockService,
        InvestProposalServiceParent investProposalServiceParent,
        InvestService investService, AccountUtils accountUtils
    ) {
        this.investProposalService = investProposalService;
        this.userService = userService;
        this.jwtService = jwtService;
        this.stockService = stockService;
        this.investProposalServiceParent = investProposalServiceParent;
        this.investService = investService;
        this.accountUtils = accountUtils;
    }

    //투자 제안 내역 달변 조회하기
    @GetMapping("/invest/history/{status}")
    public ApiResult getInvestProposal(@RequestParam("year") int year,
        @RequestParam("month") int month, @PathVariable("status") short status,
        @RequestParam("csn") Long csn
    ) throws AuthException, AuthException {
        Map<Long, String> family = new HashMap<>();
        for (FamilyInfoResponse familyInfoResponse : jwtService.getUserInfo().getFamilyInfo()) {
            family.put(familyInfoResponse.getSn(), familyInfoResponse.getName());
        }
        String string = family.get(csn);
        if (string == null) {
            throw new CustomException(ErrorCode.FAILED_NO_CHILD);
        }
        List<InvestProposalHistoryResponse> result = investProposalServiceParent.getProposalInvestHistory(
            jwtService.getUserInfo().getSn(), csn, year, month, status);
        for (InvestProposalHistoryResponse investProposalHistoryResponse : result) {
            investProposalHistoryResponse.setRecieverName(string);
        }
        return ApiUtils.success(result);
    }

    @GetMapping("/invest/{proposalId}")
    public ApiResult<InvestProposalDetailResponse> archivedDetail(@PathVariable int proposalId,
            @RequestParam("csn") long childId) throws AuthException {
        long parentId = jwtService.getUserInfo().getSn();
        boolean linked = userService.getFamilyInfo(parentId).stream().anyMatch(member -> member.getSn() == childId);
        if (!linked) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "연결된 자녀의 제안만 볼 수 있습니다.");
        }
        InvestProposal proposal = investProposalServiceParent.getProposalInvestDetail(proposalId, parentId);
        if (!Objects.equals(proposal.getChildSn(), childId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "이전 투자 제안을 찾을 수 없습니다.");
        }
        return ApiUtils.success(investProposalService.archivedDetail(proposal));
    }

    //투자제안 상세보기
    @GetMapping("/invest/{proposalId}/{year}")
    public ApiResult getInvestProposalDetail(@PathVariable("proposalId") int proposalId,
        @PathVariable("year") String year)
        throws AuthException {
        Long psn = jwtService.getUserInfo().getSn();
        InvestProposal proposalInvestDetail = investProposalServiceParent.getProposalInvestDetail(
            proposalId, psn);
        StockFindDetailResponse stockDetail = stockService.getStockDetail2(
            proposalInvestDetail.getTicker(), year);
        InvestProposalResponse investProposalResponse = null;
        if (proposalInvestDetail.getStatus() == 5) {
            investProposalResponse = investProposalService.getInvestProposalResponse(proposalId);
        }
        return ApiUtils.success(InvestProposalDetailResponse.builder().companyInfo(stockDetail)
            .requestProposal(proposalInvestDetail).responseProposal(investProposalResponse)
            .build());
    }

    //투자 수락 및 거절하기
    @PostMapping("/invest/{proposalId}")
    public ApiUtils.ApiResult responseProposal(@PathVariable("proposalId") int proposalId,
        @RequestParam("csn") Long csn,
        @RequestBody ResponseInvestProposal responseInvestProposal)
        throws AuthException {
        Long psn = jwtService.getUserInfo().getSn();
        Account account = accountUtils.getAccountByUserSerialNumberAndStatus(csn, 2);
        InvestProposal result = investProposalServiceParent.setInvestProposalServiceParent(psn,
            proposalId,
            responseInvestProposal);
        try {
            if (responseInvestProposal.isAccept()) {
                investService.investStock(account.getAccountNum(),
                    InvestStockRequest.builder().quantity(
                            result.getQuantity()).ticker(result.getTicker())
                        .trading(result.getTradingCode())
                        .build());
            }
        } catch (CustomException e) {
            result.setStatus((short) 6);
            throw e;
        }
        return ApiUtils.success(true);
    }

    @GetMapping("/invest/no-approve")
    public ApiUtils.ApiResult getNoApprove(@RequestParam("csn") Long csn) throws AuthException {
        if (!jwtService.isMyFamily(csn)) {
            throw new CustomException(ErrorCode.FAILED_NO_CHILD);
        }
        Long parentSn = jwtService.getUserInfo().getSn();
        return ApiUtils.success(
            investProposalServiceParent.getInvestProposalNoApproved(parentSn, csn));
    }
}
