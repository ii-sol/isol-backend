package shinhan.server_common.domain.user.service;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.user.dto.FamilyInfoInterface;
import shinhan.server_common.domain.user.entity.Child;
import shinhan.server_common.domain.user.entity.Family;
import shinhan.server_common.domain.user.repository.ChildRepository;
import shinhan.server_common.domain.user.repository.FamilyRepository;
import shinhan.server_common.domain.user.repository.ParentsRepository;

@Service
public class FamilyAccess {
    private final ChildRepository children;
    private final ParentsRepository parents;
    private final FamilyRepository families;

    public FamilyAccess(ChildRepository children, ParentsRepository parents, FamilyRepository families) {
        this.children = children;
        this.parents = parents;
        this.families = families;
    }

    public Child requireChild(long childId) {
        return children.findBySerialNum(childId).orElseThrow(FamilyAccess::denied);
    }

    public List<FamilyInfoInterface> linkedParents(long childId) {
        return families.findParentsInfo(childId);
    }

    public List<FamilyInfoInterface> linkedChildren(long parentId) {
        return families.findChildInfo(parentId);
    }

    public Family requireLinkedParent(long parentId, long childId) {
        var child = requireChild(childId);
        var parent = parents.findBySerialNum(parentId).orElseThrow(FamilyAccess::denied);
        return families.findByChildAndParents(child, parent).orElseThrow(FamilyAccess::denied);
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "현재 가족 관계로 요청에 접근할 수 없습니다.");
    }
}
