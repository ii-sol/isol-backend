package shinhan.server_parent.domain.mission.controller;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import shinhan.server_common.domain.mission.dto.MissionAnswerSaveRequest;
import shinhan.server_common.domain.mission.dto.MissionSaveRequest;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_parent.domain.mission.service.MissionService;

import static shinhan.server_common.global.utils.ApiUtils.error;
import static shinhan.server_common.global.utils.ApiUtils.success;

@RestController
@AllArgsConstructor
@RequestMapping("/api/missions")
public class MissionController {

    private final MissionService missionService;
    private final JwtService jwtService;

    @GetMapping("/{id}")
    public ApiUtils.ApiResult getMission(@PathVariable("id") int id) throws AuthException {
        return success(missionService.getMission(actor(), id));
    }

    @GetMapping("/{child-sn}/ongoing")
    public ApiUtils.ApiResult getOngoingMissions(@PathVariable("child-sn") long childSn) throws AuthException {
        return success(missionService.getMissions(childSn, actor(), 3, 6));
    }

    @GetMapping("/{child-sn}/pending")
    public ApiUtils.ApiResult getPendingMissions(@PathVariable("child-sn") long childSn) throws AuthException {
        return success(missionService.getMissions(childSn, actor(), 1, 2));
    }

    @GetMapping("/{child-sn}/filter")
    public ApiUtils.ApiResult getMissions(@PathVariable("child-sn") long childSn, @RequestParam(value = "status") int status, HttpServletResponse response) throws AuthException {
        long actor = actor();
        if (status >= 1 && status <= 6) {
            return success(missionService.getMissions(childSn, actor, status));
        }
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        return error("미션의 status는 1 ~ 6입니다.", HttpStatus.BAD_REQUEST);
    }

    @GetMapping("/{child-sn}/history")
    public ApiUtils.ApiResult getMissionsHistory(
            @PathVariable("child-sn") long childSn,
            @RequestParam(value = "year") int year,
            @RequestParam(value = "month") int month,
            @RequestParam(value = "status", required = false) Integer status,
            HttpServletResponse response) throws AuthException {
        long actor = actor();
        if (status == null || status == 4 || status == 5) {
            return success(missionService.getMissionsHistory(childSn, actor, year, month, status));
        }
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        return error("미션 내역의 status는 4 또는 5입니다.", HttpStatus.BAD_REQUEST);
    }

    @PostMapping("")
    public ApiUtils.ApiResult createMission(@Valid @RequestBody MissionSaveRequest missionSaveRequest) throws AuthException {
        return success(missionService.createMission(actor(), missionSaveRequest));
    }

    @PutMapping("")
    public ApiUtils.ApiResult updateMission(@Valid @RequestBody MissionAnswerSaveRequest missionAnswerSaveRequest)
            throws Exception {
        return success(missionService.updateMission(actor(), missionAnswerSaveRequest));
    }

    private long actor() throws AuthException {
        var actor = jwtService.getUserInfo();
        if (actor.getName() == null) {
            throw new AuthException("Access token required");
        }
        return actor.getSn();
    }
}
