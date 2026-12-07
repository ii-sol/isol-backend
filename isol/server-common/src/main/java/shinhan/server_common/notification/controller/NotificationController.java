package shinhan.server_common.notification.controller;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.notification.dto.NotificationFindAllResponse;
import shinhan.server_common.notification.service.GuardianNotificationInbox;
import shinhan.server_common.notification.service.SSEUtils;

import static shinhan.server_common.global.utils.ApiUtils.success;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/notifications")
public class NotificationController {
    private final SSEUtils sseUtils;
    private final GuardianNotificationInbox inbox;
    private final JwtService jwtService;

    @GetMapping("/subscribe")
    public SseEmitter subscribeSSE() throws AuthException {
        return sseUtils.subscribe(jwtService.getUserInfo().getSn());
    }

    @GetMapping
    public ApiUtils.ApiResult<List<NotificationFindAllResponse>> findAllNotifications() throws AuthException {
        return success(inbox.list(jwtService.getUserInfo().getSn()));
    }

    @PatchMapping("/{id}/read")
    public ApiUtils.ApiResult<Void> markRead(@PathVariable String id) throws AuthException {
        inbox.markRead(jwtService.getUserInfo().getSn(), id);
        return success(null);
    }

    @DeleteMapping("/{id}")
    public ApiUtils.ApiResult<Void> dismiss(@PathVariable String id) throws AuthException {
        inbox.dismiss(jwtService.getUserInfo().getSn(), id);
        return success(null);
    }

    @DeleteMapping
    public ApiUtils.ApiResult<Void> dismissAll() throws AuthException {
        inbox.dismissAll(jwtService.getUserInfo().getSn());
        return success(null);
    }
}
