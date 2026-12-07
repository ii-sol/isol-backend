package shinhan.server_parent.domain.allowance.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.allowance.service.TemporalAllowanceWorkflow;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.scheduler.dto.MonthlyAllowanceScheduleChangeOneRequest;
import shinhan.server_common.global.scheduler.dto.MonthlyAllowanceScheduleSaveOneRequest;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_parent.domain.allowance.service.AllowanceService;

import static shinhan.server_common.global.utils.ApiUtils.success;

@RestController
@RequestMapping("/api/allowance")
@RequiredArgsConstructor
public class AllowanceController {
    private final AllowanceService allowanceService;
    private final JwtService jwtService;
    private final TemporalAllowanceWorkflow workflow;

    @GetMapping("history")
    public ApiUtils.ApiResult findTotalAllowances(@RequestParam("year") Integer year,
            @RequestParam("month") Integer month, @RequestParam("csn") Long childId) throws AuthException {
        return success(allowanceService.findTotalAllowances(actor(), year, month, childId));
    }

    @PostMapping("temporal")
    public ApiUtils.ApiResult handleAllowanceAcception(@RequestParam("tempId") Integer id,
            @RequestParam("accept") Boolean accept) throws AuthException {
        workflow.decide(actor(), id, accept);
        return success(null);
    }

    @GetMapping("history/temporal/{csn}")
    public ApiUtils.ApiResult findTemporalAllowances(@PathVariable("csn") Long childId) throws AuthException {
        return success(allowanceService.findTemporalAllowances(actor(), childId));
    }

    @GetMapping("monthly/{csn}")
    public ApiUtils.ApiResult findMontlyAllowances(@PathVariable("csn") Long childId) throws AuthException {
        return success(allowanceService.findMonthlyAllowances(actor(), childId));
    }

    @PostMapping("monthly")
    public ApiUtils.ApiResult saveMonthlyAllowance(@RequestBody MonthlyAllowanceScheduleSaveOneRequest request)
            throws AuthException {
        allowanceService.createMonthlyAllowance(actor(), request);
        return success(null);
    }

    @PostMapping("monthly/change")
    public ApiUtils.ApiResult changeMonthlyAllowance(@RequestBody MonthlyAllowanceScheduleChangeOneRequest request)
            throws AuthException {
        allowanceService.changeMonthlyAllowance(actor(), request);
        return success(null);
    }

    @DeleteMapping
    public ApiUtils.ApiResult deleteMonthlyAllowance(@RequestParam("monthlyId") Integer planId,
            @RequestParam("csn") Long childId) throws AuthException {
        allowanceService.deleteMonthlyAllowance(actor(), childId, planId);
        return success(null);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiUtils.ApiResult<String>> handleStatus(ResponseStatusException error) {
        var status = HttpStatus.valueOf(error.getStatusCode().value());
        return ResponseEntity.status(status).body(ApiUtils.error(error.getReason(), status));
    }

    private long actor() throws AuthException {
        var actor = jwtService.getUserInfo();
        if (actor.getName() == null) {
            throw new AuthException("Access token required");
        }
        return actor.getSn();
    }
}
