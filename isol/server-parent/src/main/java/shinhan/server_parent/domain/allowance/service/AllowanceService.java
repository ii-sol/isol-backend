package shinhan.server_parent.domain.allowance.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.allowance.dto.parents.MonthlyAllowanceFindAllResponse;
import shinhan.server_common.domain.allowance.dto.parents.TemporalAllowanceFindAllResponse;
import shinhan.server_common.domain.allowance.dto.parents.TotalAllowanceFindAllResponse;
import shinhan.server_common.domain.allowance.entity.MonthlyAllowance;
import shinhan.server_common.domain.allowance.repository.MonthlyAllowanceRepository;
import shinhan.server_common.domain.allowance.repository.TemporalAllowanceRepository;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences;
import shinhan.server_common.domain.allowance.service.MonthlyPlanLock;
import shinhan.server_common.domain.user.service.FamilyAccess;
import shinhan.server_common.global.scheduler.dto.MonthlyAllowanceScheduleChangeOneRequest;
import shinhan.server_common.global.scheduler.dto.MonthlyAllowanceScheduleSaveOneRequest;
import shinhan.server_common.global.utils.scheduler.SchedulerUtils;

@Service
@Transactional("allowanceTransactionManager")
@RequiredArgsConstructor
public class AllowanceService {
    private static final int ACTIVE = 3;
    private static final int CANCELLED = 5;

    private final MonthlyAllowanceRepository monthlyAllowanceRepository;
    private final TemporalAllowanceRepository temporalAllowanceRepository;
    private final FamilyAccess access;
    private final SchedulerUtils schedule;
    private final MonthlyPlanLock planLock;
    private final MonthlyAllowanceOccurrences occurrences;

    public List<TotalAllowanceFindAllResponse> findTotalAllowances(
            Long actor, Integer year, Integer month, Long childId) {
        access.requireLinkedParent(actor, childId);
        List<TotalAllowanceFindAllResponse> response = new ArrayList<>();
        temporalAllowanceRepository.findByUserSerialNumberAndCreateDate(actor, year, month, childId)
                .stream().map(TotalAllowanceFindAllResponse::from).forEach(response::add);
        monthlyAllowanceRepository.findByUserSerialNumberAndCreateDate(actor, year, month, childId)
                .stream().map(TotalAllowanceFindAllResponse::from).forEach(response::add);
        return response;
    }

    public List<TemporalAllowanceFindAllResponse> findTemporalAllowances(Long actor, Long childId) {
        access.requireLinkedParent(actor, childId);
        return temporalAllowanceRepository.findByParentsSerialNumberAndChildrenSerialNumberAndStatus(actor, childId, 1)
                .stream().map(TemporalAllowanceFindAllResponse::from).toList();
    }

    public List<MonthlyAllowanceFindAllResponse> findMonthlyAllowances(Long actor, Long childId) {
        access.requireLinkedParent(actor, childId);
        var today = schedule.now().toLocalDate();
        var cutover = schedule.paymentCutover();
        return monthlyAllowanceRepository.findByParentsSerialNumberAndChildrenSerialNumberAndStatus(actor, childId, ACTIVE)
                .stream().filter(allowance -> !allowance.getDueDate().toLocalDate().isBefore(today))
                .map(allowance -> MonthlyAllowanceFindAllResponse.of(allowance,
                        schedule.monthsBetween(allowance.getCreateDate().toLocalDate(), allowance.getDueDate().toLocalDate()),
                        cutover.filter(time -> !allowance.getCreateDate().isBefore(time)).isPresent()))
                .toList();
    }

    @Transactional(value = "allowanceTransactionManager", isolation = Isolation.READ_COMMITTED)
    public void createMonthlyAllowance(long actor, MonthlyAllowanceScheduleSaveOneRequest request) {
        access.requireLinkedParent(actor, request.getChildSerialNumber());
        var cutover = requirePaymentCutover();
        validateTerms(request.getAmount(), request.getPeriod());
        planLock.acquire(actor, request.getChildSerialNumber());
        var created = schedule.now();
        boolean currentPlan = monthlyAllowanceRepository.findByParentsSerialNumberAndChildrenSerialNumberAndStatus(
                actor, request.getChildSerialNumber(), ACTIVE).stream().anyMatch(plan ->
                !plan.getCreateDate().isBefore(cutover)
                        && !plan.getDueDate().toLocalDate().isBefore(created.toLocalDate()));
        if (currentPlan) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 등록된 정기 용돈을 확인해주세요.");
        }
        var plan = MonthlyAllowance.builder()
                .price(request.getAmount())
                .parentsSerialNumber(actor)
                .childSerialNumber(request.getChildSerialNumber())
                .createDate(created)
                .dueDate(created.plusMonths(request.getPeriod()))
                .status(ACTIVE)
                .build();
        occurrences.synchronize(monthlyAllowanceRepository.save(plan));
    }

    public void changeMonthlyAllowance(long actor, MonthlyAllowanceScheduleChangeOneRequest request) {
        var plan = ownedPlan(actor, request.getChildSerialNumber(), request.getIdBeforeChange());
        var cutover = requirePaymentCutover();
        validateTerms(request.getAmount(), request.getPeriod());
        var today = schedule.now().toLocalDate();
        if (!Objects.equals(plan.getStatus(), ACTIVE) || plan.getCreateDate().isBefore(cutover)
                || plan.getDueDate().toLocalDate().isBefore(today)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이 정기 용돈 약정은 변경할 수 없어요.");
        }
        var newDue = plan.getCreateDate().plusMonths(request.getPeriod());
        if (newDue.toLocalDate().isBefore(today)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "마지막 지급일이 이미 지났어요.");
        }
        occurrences.synchronize(plan);
        plan.changeTerms(request.getAmount(), newDue);
        occurrences.synchronize(plan);
    }

    public void deleteMonthlyAllowance(long actor, long childId, int planId) {
        var plan = ownedPlan(actor, childId, planId);
        if (Objects.equals(plan.getStatus(), CANCELLED)) {
            return;
        }
        if (!Objects.equals(plan.getStatus(), ACTIVE)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "종료된 정기 용돈 약정이에요.");
        }
        plan.changeStatus(CANCELLED);
        occurrences.synchronize(plan);
    }

    private MonthlyAllowance ownedPlan(long actor, long childId, int planId) {
        access.requireLinkedParent(actor, childId);
        return monthlyAllowanceRepository.findLockedById(planId)
                .filter(plan -> Objects.equals(plan.getParentsSerialNumber(), actor)
                        && Objects.equals(plan.getChildSerialNumber(), childId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "정기 용돈 약정을 찾을 수 없어요."));
    }

    private LocalDateTime requirePaymentCutover() {
        return schedule.paymentCutover().orElseThrow(() -> new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE, "정기 용돈 등록과 변경을 준비 중이에요."));
    }

    private static void validateTerms(int amount, int period) {
        if (amount < 1 || period < 1 || period > 12) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "금액과 1~12개월의 기간을 확인해주세요.");
        }
    }
}
