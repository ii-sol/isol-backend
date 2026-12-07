package shinhan.server_common.notification.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import shinhan.server_common.domain.user.repository.ChildRepository;

@Slf4j
@Component
@RequiredArgsConstructor
public class RequestNotificationWriter {
    private final ChildRepository children;
    private final NotificationStore notifications;

    public void afterCommit(RequestNotice notice) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    store(notice);
                }
            });
        } else {
            store(notice);
        }
    }

    private void store(RequestNotice notice) {
        try {
            children.findBySerialNum(notice.childId()).ifPresent(child -> {
                if (notice.type() == RequestNotice.Type.MISSION_COMPLETION) {
                    notifications.reopen(notice, child.getName());
                } else {
                    notifications.ensure(notice, child.getName());
                }
            });
        } catch (DataAccessException unavailable) {
            // A committed request remains visible from its domain in the next inbox read.
            log.warn("Could not store a committed {} notification", notice.type());
        }
    }
}
