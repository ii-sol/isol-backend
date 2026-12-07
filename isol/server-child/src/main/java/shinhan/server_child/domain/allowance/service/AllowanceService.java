package shinhan.server_child.domain.allowance.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import shinhan.server_common.domain.allowance.dto.child.MonthlyAllowanceFindOneResponse;
import shinhan.server_common.domain.allowance.dto.child.TemporalAllowanceSaveOneRequest;
import shinhan.server_common.domain.allowance.dto.child.TemporalChildAllowanceFindAllResponse;
import shinhan.server_common.domain.allowance.dto.child.UnAcceptTemporalAllowanceFindAllResponse;
import shinhan.server_common.domain.allowance.repository.MonthlyAllowanceRepository;
import shinhan.server_common.domain.allowance.repository.TemporalAllowanceRepository;
import shinhan.server_common.domain.allowance.service.TemporalAllowanceWorkflow;
import shinhan.server_common.domain.user.repository.FamilyRepository;
import shinhan.server_common.global.utils.scheduler.SchedulerUtils;
import shinhan.server_common.global.utils.user.UserUtils;

import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(value = "allowanceTransactionManager", readOnly = true)
public class AllowanceService {

    private final MonthlyAllowanceRepository monthlyAllowanceRepository;
    private final TemporalAllowanceRepository temporalAllowanceRepository;
    private final UserUtils userUtils;
    private final TemporalAllowanceWorkflow workflow;
    private final FamilyRepository families;
    private final SchedulerUtils schedule;

    //자식 - 용돈 조르기 신청 여기서 tempUser = 자식
    @Transactional("allowanceTransactionManager")
    public void saveTemporalAllowance(Long userSerialNumber, Long psn, TemporalAllowanceSaveOneRequest request) {
        workflow.request(userSerialNumber, psn, request.getContent(), request.getAmount());
    }

    //자식 - 용돈 조르기 취소하기
    @Transactional("allowanceTransactionManager")
    public void cancelTemporalAllowance(long actor, int temporalAllowanceId) {
        workflow.cancel(actor, temporalAllowanceId);
    }

    //자식 용돈 조르기 내역 조회 (과거)
    public List<TemporalChildAllowanceFindAllResponse> findChildTemporalAllowances(Long userSerialNumber, Integer year, Integer month) {

        return temporalAllowanceRepository.findByChildSerialNumberAndCreateDateAndStatus(userSerialNumber, year, month)
                .stream().map(allowance ->{
                    String parentsName = userUtils.getParentsAlias(userSerialNumber, allowance.getParentsSerialNumber());
                    return TemporalChildAllowanceFindAllResponse.of(allowance, parentsName);
                })
                .toList();
    }

    //미승인 용돈 조르기 내역 조회
    public List<UnAcceptTemporalAllowanceFindAllResponse> findUnacceptTemporalAllowances(Long userSerialNumber) {

        return temporalAllowanceRepository.findByChildSerialNumberAndStatus(userSerialNumber, 1)
                .stream().map(allowance ->{
                    String parentsName = userUtils.getParentsAlias(userSerialNumber, allowance.getParentsSerialNumber());
                    return UnAcceptTemporalAllowanceFindAllResponse.of(allowance, parentsName);
                })
                .toList();
    }

    //정기 용돈 조회하기 ( 현재 )
    public List<MonthlyAllowanceFindOneResponse> findChildMonthlyAllowances(Long userSerialNumber) {
        var cutover = schedule.paymentCutover();
        if (cutover.isEmpty()) {
            return List.of();
        }
        var today = schedule.now().toLocalDate();
        var linkedParents = families.findParentsInfo(userSerialNumber).stream()
                .collect(Collectors.toMap(parent -> parent.getSn(), Function.identity(), (first, second) -> first));
        return monthlyAllowanceRepository.findByChildSerialNumberAndStatus(userSerialNumber, 3)
                .stream().filter(allowance -> linkedParents.containsKey(allowance.getParentsSerialNumber())
                        && !allowance.getCreateDate().isBefore(cutover.get())
                        && !allowance.getDueDate().toLocalDate().isBefore(today))
                .map(allowance -> MonthlyAllowanceFindOneResponse.of(allowance,
                        schedule.monthsBetween(allowance.getCreateDate().toLocalDate(),
                                allowance.getDueDate().toLocalDate()),
                        linkedParents.get(allowance.getParentsSerialNumber()).getName()))
                .toList();
    }
}
