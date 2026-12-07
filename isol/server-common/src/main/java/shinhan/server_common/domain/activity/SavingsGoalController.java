package shinhan.server_common.domain.activity;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.user.service.FamilyAccess;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.global.utils.ApiUtils.ApiResult;

import static shinhan.server_common.domain.activity.SavingsGoalModels.*;

@RestController
@RequestMapping("/api/v2/education/goals")
class SavingsGoalController {
    private final FamilyAccess family;
    private final JwtService jwt;
    private final ObjectProvider<SavingsGoalRecords> storage;

    SavingsGoalController(FamilyAccess family, JwtService jwt, ObjectProvider<SavingsGoalRecords> storage) {
        this.family = family;
        this.jwt = jwt;
        this.storage = storage;
    }

    @GetMapping
    ApiResult<List<Goal>> list(@RequestParam(required = false) Long childId,
                              @RequestParam(required = false) Boolean archived,
                              @RequestParam(defaultValue = "0") int page,
                              @RequestParam(defaultValue = "30") int size) throws AuthException {
        long actor = actor();
        boolean parent = childId != null && childId != actor;
        if (parent) family.requireLinkedParent(actor, childId);
        else family.requireChild(actor);
        return ApiUtils.success(records().list(parent ? childId : actor, parent, archived, offset(page, size), size));
    }

    @GetMapping("/{id}")
    ApiResult<Goal> detail(@PathVariable String id) throws AuthException {
        long actor = actor();
        return ApiUtils.success(recordsForChild(actor).detail(actor, identifier(id)));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ApiResult<Goal> create(@RequestBody GoalInput input,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) throws AuthException {
        long actor = actor();
        return ApiUtils.success(recordsForChild(actor).create(actor, key, draft(input)));
    }

    @PutMapping("/{id}")
    ApiResult<Goal> update(@PathVariable String id, @RequestBody GoalInput input) throws AuthException {
        long actor = actor();
        var records = recordsForChild(actor);
        if (input.archived() == null || input.shared() == null) throw badInput("공유 및 보관 상태를 확인해주세요.");
        return ApiUtils.success(records.update(actor, identifier(id), draft(input), whole(input.version(), 1, "기록 버전을"),
                input.archived()));
    }

    @GetMapping("/{id}/decisions")
    ApiResult<List<Decision>> decisions(@PathVariable String id, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "30") int size) throws AuthException {
        long actor = actor();
        return ApiUtils.success(recordsForChild(actor).decisions(actor, identifier(id), offset(page, size), size));
    }

    @PostMapping("/{id}/decisions")
    @ResponseStatus(HttpStatus.CREATED)
    ApiResult<Decision> decide(@PathVariable String id, @RequestBody DecisionInput input,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) throws AuthException {
        long actor = actor();
        var records = recordsForChild(actor);
        if (input.choice() == null) throw badInput("구매에 대해 어떤 선택을 했는지 알려주세요.");
        return ApiUtils.success(records.decide(actor, identifier(id), key, input.choice(),
                whole(input.priceWon(), 1, "물건 가격을"), content(input.reason(), 240, "선택한 이유를")));
    }

    private SavingsGoalRecords recordsForChild(long actor) {
        family.requireChild(actor);
        return records();
    }

    private SavingsGoalRecords records() {
        var records = storage.getIfAvailable();
        if (records == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "저축 목표를 지금 이용할 수 없어요.");
        return records;
    }

    private long actor() throws AuthException {
        return jwt.getUserInfo().getSn();
    }

    private static Draft draft(GoalInput input) {
        LocalDate date = input.targetDate();
        if (date != null && (date.getYear() < 1000 || date.getYear() > 9999)) throw badInput("목표 날짜를 확인해주세요.");
        return new Draft(content(input.title(), 80, "목표 이름을"), whole(input.targetWon(), 1, "목표 금액을"),
                whole(input.savedWon(), 0, "기록할 금액을"), whole(input.weeklyWon(), 0, "매주 모을 금액을"), date,
                Boolean.TRUE.equals(input.shared()));
    }

    private static int whole(JsonNode input, int minimum, String label) {
        if (input == null || !input.isIntegralNumber() || !input.canConvertToInt() || input.intValue() < minimum) {
            throw badInput(label + " 정수로 입력해주세요.");
        }
        return input.intValue();
    }

    private static String content(String input, int max, String label) {
        if (input == null || input.isBlank() || input.strip().length() > max) {
            throw badInput(label + " " + max + "자 이내로 입력해주세요.");
        }
        return input.strip();
    }

    private static int offset(int page, int size) {
        if (page < 0 || page > 100_000 || size < 1 || size > 50) throw badInput("조회 범위를 확인해주세요.");
        return page * size;
    }

    private static String identifier(String id) {
        if (!id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) throw badInput("목표 번호를 확인해주세요.");
        return id;
    }

    private static ResponseStatusException badInput(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResult<String>> status(ResponseStatusException error) {
        return failure(HttpStatus.valueOf(error.getStatusCode().value()), error.getReason());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, DateTimeParseException.class})
    ResponseEntity<ApiResult<String>> invalid() {
        return failure(HttpStatus.BAD_REQUEST, "목표와 구매 기록의 입력을 확인해주세요.");
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiResult<String>> unavailable() {
        return failure(HttpStatus.SERVICE_UNAVAILABLE, "저축 목표를 지금 불러오지 못했어요.");
    }

    private static ResponseEntity<ApiResult<String>> failure(HttpStatus status, String reason) {
        return ResponseEntity.status(status).body(ApiUtils.error(reason, status));
    }

    record GoalInput(String title, JsonNode targetWon, JsonNode savedWon, JsonNode weeklyWon,
                     LocalDate targetDate, Boolean shared, JsonNode version, Boolean archived) {}
    record DecisionInput(Choice choice, JsonNode priceWon, String reason) {}
}
