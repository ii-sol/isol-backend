package shinhan.server_common.domain.simulation;

import java.math.BigDecimal;
import org.springframework.stereotype.Component;
import shinhan.server_common.domain.user.entity.Child;
import shinhan.server_common.domain.user.repository.ChildManageRepository;
import shinhan.server_common.domain.user.repository.ChildRepository;
import shinhan.server_common.domain.user.repository.FamilyRepository;
import shinhan.server_common.domain.user.repository.ParentsRepository;

@Component
class SimulationAccess {
    private final ChildRepository children;
    private final ParentsRepository parents;
    private final FamilyRepository families;
    private final ChildManageRepository childManagement;

    SimulationAccess(ChildRepository children, ParentsRepository parents, FamilyRepository families,
                     ChildManageRepository childManagement) {
        this.children = children;
        this.parents = parents;
        this.families = families;
        this.childManagement = childManagement;
    }

    Child requireChild(long actorId) {
        return children.findBySerialNum(actorId).orElseThrow(SimulationModels::forbidden);
    }

    void requireLinkedParent(long parentId, long childId) {
        Child child = requireChild(childId);
        var parent = parents.findBySerialNum(parentId).orElseThrow(SimulationModels::forbidden);
        if (families.findByChildAndParents(child, parent).isEmpty()) {
            throw SimulationModels.forbidden();
        }
    }

    void requireViewer(long actorId, long childId) {
        if (actorId == childId) {
            requireChild(actorId);
        } else {
            requireLinkedParent(actorId, childId);
        }
    }

    void checkPurchaseLimit(long childId, BigDecimal totalKrw) {
        var settings = childManagement.findByChild(requireChild(childId));
        if (settings.isPresent()) {
            BigDecimal limitKrw = BigDecimal.valueOf(settings.get().getInvestLimit()).movePointRight(4);
            if (totalKrw.compareTo(limitKrw) > 0) {
                throw SimulationModels.conflict("보호자가 설정한 모의투자 한도를 넘었어요.");
            }
        }
    }
}
