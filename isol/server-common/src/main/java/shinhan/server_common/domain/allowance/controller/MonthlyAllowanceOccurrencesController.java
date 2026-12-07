package shinhan.server_common.domain.allowance.controller;

import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences.Detail;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences.Plan;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.global.utils.ApiUtils.ApiResult;

@RestController
@RequestMapping("/api/v2/allowance-plans")
class MonthlyAllowanceOccurrencesController {
    private final MonthlyAllowanceOccurrences occurrences;
    private final JwtService jwt;

    MonthlyAllowanceOccurrencesController(MonthlyAllowanceOccurrences occurrences, JwtService jwt) {
        this.occurrences = occurrences;
        this.jwt = jwt;
    }

    @GetMapping
    ApiResult<List<Plan>> list(@RequestParam(name = "childId", required = false) Long childId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) throws AuthException {
        return ApiUtils.success(occurrences.list(actor(), childId, page, size));
    }

    @GetMapping("/{id}/occurrences")
    ApiResult<Detail> detail(@PathVariable("id") int id) throws AuthException {
        return ApiUtils.success(occurrences.detail(actor(), id));
    }

    private long actor() throws AuthException {
        var actor = jwt.getUserInfo();
        if (actor.getName() == null) {
            throw new AuthException("Access token required");
        }
        return actor.getSn();
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResult<String>> responseError(ResponseStatusException error) {
        var status = HttpStatus.valueOf(error.getStatusCode().value());
        return ResponseEntity.status(status).body(ApiUtils.error(error.getReason(), status));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiResult<String>> storageError(DataAccessException error) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(
                ApiUtils.error("정기 용돈 회차 내역을 불러오지 못했어요.", HttpStatus.SERVICE_UNAVAILABLE));
    }
}
