package shinhan.server_common.domain.account.service;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.user.dto.FamilyInfoInterface;
import shinhan.server_common.domain.user.entity.Child;
import shinhan.server_common.domain.user.entity.Parents;
import shinhan.server_common.domain.user.repository.ChildRepository;
import shinhan.server_common.domain.user.repository.ParentsRepository;
import shinhan.server_common.domain.user.service.FamilyAccess;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.exception.ErrorCode;

@Component
class AccountAccess {
    private final ChildRepository children;
    private final ParentsRepository parents;
    private final FamilyAccess families;

    AccountAccess(ChildRepository children, ParentsRepository parents, FamilyAccess families) {
        this.children = children;
        this.parents = parents;
        this.families = families;
    }

    List<FamilyInfoInterface> familyRecipients(long actor, int status) {
        return switch (status) {
            case AccountTransferService.CHILD_SPENDING -> families.linkedParents(actor);
            case AccountTransferService.PARENT_SPENDING -> families.linkedChildren(actor);
            default -> throw forbidden();
        };
    }

    void requireLinkedParent(long parentId, long childId) {
        families.requireLinkedParent(parentId, childId);
    }

    void requireSpendingAccountOwner(long actor, int status) {
        boolean owner = switch (status) {
            case 1 -> children.findBySerialNum(actor).isPresent();
            case 3 -> parents.findBySerialNum(actor).isPresent();
            default -> false;
        };
        if (!owner) {
            throw forbidden();
        }
    }

    void requireCustomer(long actor) {
        if (children.findBySerialNum(actor).isEmpty() && parents.findBySerialNum(actor).isEmpty()) {
            throw forbidden();
        }
    }

    String customerName(long actor) {
        return children.findBySerialNum(actor).map(Child::getName)
                .or(() -> parents.findBySerialNum(actor).map(Parents::getName))
                .orElseThrow(() -> new CustomException(ErrorCode.NOT_FOUND_USER));
    }

    String historyName(long actor) {
        // Legacy investment entries identify their clearing account by this serial number.
        return actor == 300L ? "stock" : customerName(actor);
    }

    String receiverName(long actor, int status) {
        return switch (status) {
            case 1 -> children.findBySerialNum(actor).map(Child::getName).orElseThrow(AccountAccess::missingAccount);
            case 3 -> parents.findBySerialNum(actor).map(Parents::getName).orElseThrow(AccountAccess::missingAccount);
            default -> throw missingAccount();
        };
    }

    private static CustomException missingAccount() {
        return new CustomException(ErrorCode.NOT_FOUND_ACCOUNT);
    }

    private static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "이 계좌를 사용할 권한이 없어요.");
    }
}
