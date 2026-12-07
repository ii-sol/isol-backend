package shinhan.server_child.domain.mission.controller;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.mission.service.MissionOperations;
import shinhan.server_common.domain.mission.service.MissionOperations.Actor;
import shinhan.server_common.domain.mission.dto.MissionAnswerSaveRequest;
import shinhan.server_common.domain.mission.dto.MissionFindOneResponse;
import shinhan.server_common.domain.mission.dto.MissionSaveRequest;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.utils.ApiUtils;

import java.util.List;

import static shinhan.server_common.global.utils.ApiUtils.error;
import static shinhan.server_common.global.utils.ApiUtils.success;

@RestController
@AllArgsConstructor
@RequestMapping("/api/missions")
public class MissionController {

    private final MissionOperations missionService;
    private final JwtService jwtService;

    @GetMapping("/{id}")
    public ApiUtils.ApiResult getMission(@PathVariable("id") int id) throws AuthException {
        return success(missionService.detail(actor(), id));
    }

    @GetMapping("/ongoing")
    public ApiUtils.ApiResult getOngoingMissions() throws Exception {
        Actor actor = actor();
        List<MissionFindOneResponse> missions = missionService.list(actor, actor.id(), 3, 6);
        return success(missions);
    }

    @GetMapping("/pending")
    public ApiUtils.ApiResult getPendingMissions() throws Exception {
        Actor actor = actor();
        List<MissionFindOneResponse> missions = missionService.list(actor, actor.id(), 1, 2);
        return success(missions);
    }

    @GetMapping("/filter")
    public ApiUtils.ApiResult getMissions(@RequestParam(value = "status") int status, HttpServletResponse response) throws Exception {
        Actor actor = actor();

        if (status >= 1 && status <= 6) {
            List<MissionFindOneResponse> missions = missionService.list(actor, actor.id(), status, status);
            return success(missions);
        } else {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return error("미션의 status는 1 ~ 6입니다.", HttpStatus.BAD_REQUEST);
        }

    }

    @GetMapping("/history")
    public ApiUtils.ApiResult getMissionsHistory(@RequestParam(value = "year") int year, @RequestParam(value = "month") int month, @RequestParam(value = "status", required = false) Integer status, HttpServletResponse response) throws Exception {

        Actor actor = actor();

        if (status == null || status == 4 || status == 5) {
            List<MissionFindOneResponse> missions = missionService.history(actor, actor.id(), year, month, status);
            return success(missions);
        } else {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return error("미션 내역의 status는 4 또는 5입니다.", HttpStatus.BAD_REQUEST);
        }
    }

    @PostMapping("")
    public ApiUtils.ApiResult createMission(@Valid @RequestBody MissionSaveRequest request) throws AuthException {
        return success(missionService.create(actor(), request));
    }

    @PutMapping("")
    public ApiUtils.ApiResult updateMission(@Valid @RequestBody MissionAnswerSaveRequest request) throws Exception {
        return success(missionService.answer(actor(), request));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiUtils.ApiResult<String>> missionErrors(ResponseStatusException failure) {
        HttpStatus status = HttpStatus.valueOf(failure.getStatusCode().value());
        return ResponseEntity.status(status).body(error(failure.getReason(), status));
    }

    private Actor actor() throws AuthException {
        var actor = jwtService.getUserInfo();
        if (actor.getName() == null) {
            throw new AuthException("Access token required");
        }
        return Actor.child(actor.getSn());
    }
}
