package shinhan.server_common.domain.loan.repository;

import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import shinhan.server_common.domain.loan.dto.LoanDto;
import shinhan.server_common.domain.loan.entity.Loan;

import java.util.List;
import java.util.Optional;


public interface LoanRepository extends JpaRepository<Loan, Long> {

    List<Loan> findByParentIdAndChildIdInAndStatus(long parentId, List<Long> childIds, int status);

    @Query("SELECT new shinhan.server_common.domain.loan.dto.LoanDto(" +
            "l.id, l.dueDate, l.createDate, l.period, l.childId, l.parentId, l.interestRate, " +
            "l.amount, l.balance, l.status, l.title, l.message) " +
            "FROM Loan l WHERE l.childId = :childId")
    List<LoanDto> findByChildID(@Param("childId") Long childId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT l FROM Loan l WHERE l.id = :loanId")
    Optional<Loan> findDecisionTarget(@Param("loanId") int loanId);

    @Modifying
    @Transactional
    @Query("UPDATE Loan l SET l.status = :status WHERE l.id = :id AND l.parentId = :actor AND l.status = 1")
    int decidePendingLoan(@Param("id") int loanId, @Param("actor") long actor, @Param("status") int status);

    @Query("SELECT new shinhan.server_common.domain.loan.dto.LoanDto(" +
            "l.id, l.dueDate, l.createDate, l.period, l.childId, l.parentId, l.interestRate, " +
            "l.amount, l.balance, l.status, l.title, l.message) " +
            "FROM Loan l WHERE l.id = :id")
    LoanDto findLoanById(@Param("id") int loanId);

}
