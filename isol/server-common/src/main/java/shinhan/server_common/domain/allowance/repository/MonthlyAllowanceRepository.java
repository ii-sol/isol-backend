package shinhan.server_common.domain.allowance.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import shinhan.server_common.domain.allowance.entity.MonthlyAllowance;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;


public interface MonthlyAllowanceRepository extends JpaRepository<MonthlyAllowance, Integer> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM MonthlyAllowance m WHERE m.id = :id")
    Optional<MonthlyAllowance> findLockedById(@Param("id") int id);

    List<MonthlyAllowance> findByChildSerialNumberOrderByIdDesc(long childId, Pageable pageable);

    List<MonthlyAllowance> findByChildSerialNumberAndParentsSerialNumberOrderByIdDesc(
            long childId, long parentId, Pageable pageable);

    List<MonthlyAllowance> findByChildSerialNumberAndStatus(Long serialNumber, Integer status);
    @Query("SELECT m FROM MonthlyAllowance m " +
            "WHERE m.parentsSerialNumber = :serialNumber " +
            "AND m.childSerialNumber = :csn " +
            "AND FUNCTION('MONTH', m.createDate) = :month " +
            "AND FUNCTION('YEAR', m.createDate) = :year")
    List<MonthlyAllowance> findByUserSerialNumberAndCreateDate(
            @Param("serialNumber") Long serialNumber,
            @Param("year") Integer year,
            @Param("month") Integer month,
            @Param("csn") Long csn);

    @Query("SELECT m FROM MonthlyAllowance m " +
            "WHERE m.parentsSerialNumber = :serialNumber " +
            "AND m.childSerialNumber = :csn " +
            "AND m.status = :status")
    List<MonthlyAllowance> findByParentsSerialNumberAndChildrenSerialNumberAndStatus(
            @Param("serialNumber") Long serialNumber,
            @Param("csn") Long csn,
            @Param("status") Integer status);
}
