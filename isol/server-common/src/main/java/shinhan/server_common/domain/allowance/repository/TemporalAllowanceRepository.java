package shinhan.server_common.domain.allowance.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import shinhan.server_common.domain.allowance.entity.TemporalAllowance;

import java.util.List;
import java.util.Optional;

public interface TemporalAllowanceRepository extends JpaRepository<TemporalAllowance, Integer>{

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM TemporalAllowance t WHERE t.id = :id")
    Optional<TemporalAllowance> findLocked(@Param("id") int id);

    List<TemporalAllowance> findByChildSerialNumberOrderByIdDesc(long childId, Pageable page);

    @Query("""
            SELECT t FROM TemporalAllowance t WHERE t.childSerialNumber = :childId AND t.parentsSerialNumber = :parentId
            ORDER BY CASE WHEN t.status IN (1, 7, 8) THEN 0 ELSE 1 END, t.id DESC
            """)
    List<TemporalAllowance> findParentInbox(@Param("childId") long childId, @Param("parentId") long parentId, Pageable page);

    List<TemporalAllowance> findTop50ByStatusOrderByIdAsc(int status);

    List<TemporalAllowance> findByParentsSerialNumberAndChildSerialNumberInAndStatusIn(
            long parentId, List<Long> childIds, List<Integer> statuses);

    List<TemporalAllowance> findByChildSerialNumberAndStatus(Long userSerialNumber, Integer status);

    @Query("SELECT t FROM TemporalAllowance t " +
            "WHERE t.childSerialNumber = :serialNumber " +
            "AND t.status IN (4, 5, 6) " +
            "AND FUNCTION('MONTH', t.createDate) = :month " +
            "AND FUNCTION('YEAR', t.createDate) = :year")
    List<TemporalAllowance> findByChildSerialNumberAndCreateDateAndStatus(
            @Param("serialNumber") Long serialNumber,
            @Param("year") Integer year,
            @Param("month") Integer month);

    @Query("SELECT m FROM TemporalAllowance m " +
            "WHERE m.parentsSerialNumber = :serialNumber " +
            "AND m.childSerialNumber = :csn " +
            "AND FUNCTION('MONTH', m.createDate) = :month " +
            "AND FUNCTION('YEAR', m.createDate) = :year")
    List<TemporalAllowance> findByUserSerialNumberAndCreateDate(
            @Param("serialNumber") Long serialNumber,
            @Param("year") Integer year,
            @Param("month") Integer month,
            @Param("csn") Long csn);

    @Query("SELECT m FROM TemporalAllowance m " +
            "WHERE m.parentsSerialNumber = :serialNumber " +
            "AND m.childSerialNumber = :csn " +
            "AND m.status = :status")
    List<TemporalAllowance> findByParentsSerialNumberAndChildrenSerialNumberAndStatus(
            @Param("serialNumber") Long serialNumber,
            @Param("csn") Long csn,
            @Param("status") Integer status);
}
