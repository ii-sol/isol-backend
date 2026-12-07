package shinhan.server_common.domain.activity;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.activity.CalendarModels.Item;
import shinhan.server_common.domain.activity.CalendarModels.Items;
import shinhan.server_common.domain.activity.CalendarModels.Month;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.global.utils.ApiUtils.ApiResult;

@RestController
@RequestMapping("/api/v2/activity/calendar")
class FinancialCalendarController {
    private final FinancialCalendar calendar;
    private final JwtService jwt;

    FinancialCalendarController(FinancialCalendar calendar, JwtService jwt) {
        this.calendar = calendar;
        this.jwt = jwt;
    }

    @GetMapping
    ApiResult<Month> month(@RequestParam String month, @RequestParam(required = false) Long childId) throws AuthException {
        return ApiUtils.success(calendar.month(actor(), childId, YearMonth.parse(month)));
    }

    @GetMapping("/items")
    ApiResult<Items> items(@RequestParam String date, @RequestParam(required = false) Long childId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) throws AuthException {
        return ApiUtils.success(calendar.items(actor(), childId, LocalDate.parse(date), page, size));
    }

    @PostMapping("/records")
    @ResponseStatus(HttpStatus.CREATED)
    ApiResult<Item> create(@RequestBody SpendingInput input,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) throws AuthException {
        return ApiUtils.success(calendar.create(actor(), key, input.date(), input.amountWon(), input.note()));
    }

    @PutMapping("/records/{id}")
    ApiResult<Item> update(@PathVariable String id, @RequestBody SpendingInput input) throws AuthException {
        return ApiUtils.success(calendar.update(actor(), id, input.date(), input.amountWon(), input.note()));
    }

    @DeleteMapping("/records/{id}")
    ApiResult<Void> delete(@PathVariable String id) throws AuthException {
        calendar.delete(actor(), id);
        return ApiUtils.success(null);
    }

    private long actor() throws AuthException {
        return jwt.getUserInfo().getSn();
    }

    @ExceptionHandler(DateTimeParseException.class)
    ResponseEntity<ApiResult<String>> invalidDate() {
        return failure(HttpStatus.BAD_REQUEST, "올바른 월과 날짜를 입력해주세요.");
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResult<String>> status(ResponseStatusException error) {
        return failure(HttpStatus.valueOf(error.getStatusCode().value()), error.getReason());
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiResult<String>> database() {
        return failure(HttpStatus.SERVICE_UNAVAILABLE, "지출 기록을 지금 처리할 수 없습니다.");
    }

    private static ResponseEntity<ApiResult<String>> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(ApiUtils.error(message, status));
    }

    record SpendingInput(LocalDate date, Integer amountWon, String note) {}
}
