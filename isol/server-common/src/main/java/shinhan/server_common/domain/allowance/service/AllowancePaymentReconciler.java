package shinhan.server_common.domain.allowance.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "isol.allowance.reconcile-payments", havingValue = "true")
class AllowancePaymentReconciler {
    private static final Logger log = LoggerFactory.getLogger(AllowancePaymentReconciler.class);
    private final TemporalAllowanceWorkflow workflow;

    AllowancePaymentReconciler(TemporalAllowanceWorkflow workflow) {
        this.workflow = workflow;
    }

    @Scheduled(fixedDelayString = "${isol.allowance.reconcile-delay-ms:60000}")
    void reconcile() {
        for (var pending : workflow.pendingPayments()) {
            try {
                workflow.reconcilePayment(pending);
            } catch (RuntimeException pendingRetry) {
                log.debug("Allowance payment requires recovery: {}", pendingRetry.getClass().getSimpleName());
            }
        }
    }
}
