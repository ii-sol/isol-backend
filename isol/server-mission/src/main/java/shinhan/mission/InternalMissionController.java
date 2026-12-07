package shinhan.mission;

import jakarta.validation.Valid;
import java.util.List;
import org.apache.coyote.BadRequestException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.mission.dto.MissionAnswerSaveRequest;
import shinhan.server_common.domain.mission.dto.MissionFindOneResponse;
import shinhan.server_common.domain.mission.dto.MissionSaveRequest;
import shinhan.server_common.domain.mission.service.MissionOperations.Actor;
import shinhan.server_common.domain.mission.service.MissionOperations.Role;
import shinhan.server_common.notification.service.RequestNotice;

@RestController
@RequestMapping("/internal/mission/v1")
class InternalMissionController {
    private final MissionWorkflow missions;
    private final MissionOutbox outbox;

    InternalMissionController(MissionWorkflow missions, MissionOutbox outbox) {
        this.missions = missions;
        this.outbox = outbox;
    }

    @GetMapping("/health")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void ready() {
        outbox.checkSchema();
    }

    @GetMapping("/missions/{id}")
    MissionFindOneResponse detail(@RequestParam long actorId, @RequestParam Role role, @PathVariable int id) {
        return missions.detail(actor(actorId, role), id);
    }

    @GetMapping("/missions")
    List<MissionFindOneResponse> list(@RequestParam long actorId, @RequestParam Role role, @RequestParam long childId,
                                      @RequestParam int firstStatus, @RequestParam int secondStatus) {
        return missions.list(actor(actorId, role), childId, firstStatus, secondStatus);
    }

    @GetMapping("/history")
    List<MissionFindOneResponse> history(@RequestParam long actorId, @RequestParam Role role, @RequestParam long childId,
                                         @RequestParam int year, @RequestParam int month,
                                         @RequestParam(required = false) Integer status) {
        return missions.history(actor(actorId, role), childId, year, month, status);
    }

    @PostMapping("/missions")
    MissionFindOneResponse create(@RequestParam long actorId, @RequestParam Role role,
                                  @Valid @RequestBody MissionSaveRequest request) {
        return missions.create(actor(actorId, role), request);
    }

    @PutMapping("/missions")
    MissionFindOneResponse answer(@RequestParam long actorId, @RequestParam Role role,
                                  @Valid @RequestBody MissionAnswerSaveRequest request) throws BadRequestException {
        return missions.answer(actor(actorId, role), request);
    }

    @GetMapping("/guardian/{guardianId}/pending")
    List<RequestNotice> pending(@PathVariable long guardianId) {
        return missions.pending(guardianId);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Failure> handle(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).body(new Failure(failure.getReason()));
    }

    @ExceptionHandler(BadRequestException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Failure invalidState(BadRequestException failure) {
        return new Failure(failure.getMessage());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Failure invalidBody() {
        return new Failure("미션 요청을 확인해 주세요.");
    }

    @ExceptionHandler(DataAccessException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    Failure databaseUnavailable() {
        return new Failure("미션에 잠시 연결할 수 없어요.");
    }

    private static Actor actor(long actorId, Role role) {
        if (actorId <= 0) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "미션에 접근할 권한이 없어요.");
        return new Actor(actorId, role);
    }

    record Failure(String message) {}
}
