package shinhan.server_child.domain.mission.controller;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import shinhan.server_child.domain.mission.service.MissionService;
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

    private final MissionService missionService;
    private final JwtService jwtService;

    @GetMapping("/{id}")
    public ApiUtils.ApiResult getMission(@PathVariable("id") int id) throws AuthException {
        return success(missionService.getMission(actor(), id));
    }

    @GetMapping("/ongoing")
    public ApiUtils.ApiResult getOngoingMissions() throws Exception {
        long childSn = actor();

        List<MissionFindOneResponse> missions = missionService.getMissions(childSn, 3, 6);
        return success(missions);
    }

    @GetMapping("/pending")
    public ApiUtils.ApiResult getPendingMissions() throws Exception {
        long childSn = actor();

        List<MissionFindOneResponse> missions = missionService.getMissions(childSn, 1, 2);
        return success(missions);
    }

    @GetMapping("/filter")
    public ApiUtils.ApiResult getMissions(@RequestParam(value = "status") int status, HttpServletResponse response) throws Exception {
        long childSn = actor();

        if (status >= 1 && status <= 6) {
            List<MissionFindOneResponse> missions = missionService.getMissions(childSn, status);
            return success(missions);
        } else {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return error("미션의 status는 1 ~ 6입니다.", HttpStatus.BAD_REQUEST);
        }

    }

    @GetMapping("/history")
    public ApiUtils.ApiResult getMissionsHistory(@RequestParam(value = "year") int year, @RequestParam(value = "month") int month, @RequestParam(value = "status", required = false) Integer status, HttpServletResponse response) throws Exception {

        long childSn = actor();

        if (status == null || status == 4 || status == 5) {
            List<MissionFindOneResponse> missions = missionService.getMissionsHistory(childSn, year, month, status);
            return success(missions);
        } else {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return error("미션 내역의 status는 4 또는 5입니다.", HttpStatus.BAD_REQUEST);
        }
    }

    @PostMapping("")
    public ApiUtils.ApiResult createMission(@Valid @RequestBody MissionSaveRequest request) throws AuthException {
        return success(missionService.createMission(actor(), request));
    }

    @PutMapping("")
    public ApiUtils.ApiResult updateMission(@Valid @RequestBody MissionAnswerSaveRequest request) throws Exception {
        return success(missionService.updateMission(actor(), request));
    }

    private long actor() throws AuthException {
        var actor = jwtService.getUserInfo();
        if (actor.getName() == null) {
            throw new AuthException("Access token required");
        }
        return actor.getSn();
    }
}
