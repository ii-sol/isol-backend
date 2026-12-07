package shinhan.server_parent.domain.allowance.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences;
import shinhan.server_common.global.utils.scheduler.SchedulerUtils;

@Component
@RequiredArgsConstructor
@Slf4j
class MonthlyAllowanceWorker {
    private final MonthlyAllowanceOccurrences occurrences;

    @Scheduled(cron = "0 0/5 * * * *", zone = SchedulerUtils.SEOUL)
    public void payOnDueDate() {
        for (int planId : occurrences.work()) {
            try {
                occurrences.run(planId);
            } catch (RuntimeException error) {
                log.warn("Monthly allowance payment could not complete for plan {} ({})",
                        planId, error.getClass().getSimpleName());
            }
        }
    }
}
