package shinhan.server_child.domain.user.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import shinhan.server_common.notification.service.SSEUtils;

@Component
@RequiredArgsConstructor
@Slf4j
class FamilyNotifications {
    private final SSEUtils notifications;

    @TransactionalEventListener
    void notifyGuardian(UserService.FamilyLinked linked) {
        try {
            notifications.sendNotification(linked.parentId(), linked.childName(), 1,
                    linked.childName() + "님이 보호자로 연결했어요.");
        } catch (RuntimeException unavailable) {
            log.warn("Could not store the notification for a completed family connection");
        }
    }
}
