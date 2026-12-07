package shinhan.server_common.domain.mission.repository;

import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import shinhan.server_common.domain.mission.entity.Mission;

import java.util.List;
import java.util.Optional;

public interface MissionRepository extends JpaRepository<Mission, Integer> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM Mission m WHERE m.id = :id")
    Optional<Mission> findLockedById(@Param("id") int id);

    List<Mission> findByParentsSnAndChildSnInAndStatusIn(long parentId, List<Long> childIds, List<Integer> statuses);

    @Query("SELECT m " +
            "FROM Mission m " +
            "WHERE 1 = 1 " +
            "AND m.childSn = :childSn " +
            "AND (m.status = :s1 OR m.status = :s2) " +
            "ORDER BY m.id")
    List<Mission> findChildMissions(@Param("childSn") long childSn, @Param("s1") int s1, @Param("s2") int s2);

    @Query("SELECT m " +
            "FROM Mission m " +
            "WHERE 1 = 1 " +
            "AND m.childSn = :childSn " +
            "AND m.status = :s " +
            "ORDER BY m.id")
    List<Mission> findChildMissions(@Param("childSn") long childSn, @Param("s") int s);

    @Query("SELECT m " +
            "FROM Mission m " +
            "WHERE 1 = 1 " +
            "AND m.childSn = :childSn " +
            "AND m.status IN (4, 5) " +
            "AND FUNCTION('YEAR', COALESCE(m.completeDate, m.createDate)) = :year " +
            "AND FUNCTION('MONTH', COALESCE(m.completeDate, m.createDate)) = :month " +
            "ORDER BY COALESCE(m.completeDate, m.createDate) DESC, m.id DESC")
    List<Mission> findChildMissionsHistory(@Param("childSn") long childSn, @Param("year") int year, @Param("month") int month);

    @Query("SELECT m " +
            "FROM Mission m " +
            "WHERE 1 = 1 " +
            "AND m.childSn = :childSn " +
            "AND m.status = :status " +
            "AND FUNCTION('YEAR', COALESCE(m.completeDate, m.createDate)) = :year " +
            "AND FUNCTION('MONTH', COALESCE(m.completeDate, m.createDate)) = :month " +
            "ORDER BY COALESCE(m.completeDate, m.createDate) DESC, m.id DESC")
    List<Mission> findChildMissionsHistory(@Param("childSn") long childSn, @Param("year") int year, @Param("month") int month, @Param("status") int status);


    @Query("SELECT m " +
        "FROM Mission m " +
        "WHERE 1 = 1 " +
        "AND m.childSn = :childSn " +
        "AND m.parentsSn = :parentsSn " +
        "AND (m.status = :s1 OR m.status = :s2) " +
        "ORDER BY m.id")
    List<Mission> findParentsMissions(@Param("childSn") long childSn, @Param("parentsSn") long parentsSn, @Param("s1") int s1, @Param("s2") int s2);

    @Query("SELECT m " +
        "FROM Mission m " +
        "WHERE 1 = 1 " +
        "AND m.childSn = :childSn " +
        "AND m.parentsSn = :parentsSn " +
        "AND m.status = :s " +
        "ORDER BY m.id")
    List<Mission> findParentsMissions(@Param("childSn") long childSn, @Param("parentsSn") long parentsSn, @Param("s") int s);

    @Query("SELECT m " +
        "FROM Mission m " +
        "WHERE 1 = 1 " +
        "AND m.childSn = :childSn " +
        "AND m.parentsSn = :parentsSn " +
        "AND m.status IN (4, 5) " +
        "AND FUNCTION('YEAR', COALESCE(m.completeDate, m.createDate)) = :year " +
        "AND FUNCTION('MONTH', COALESCE(m.completeDate, m.createDate)) = :month " +
        "ORDER BY COALESCE(m.completeDate, m.createDate) DESC, m.id DESC")
    List<Mission> findParentsMissionsHistory(@Param("childSn") long childSn, @Param("parentsSn") long parentsSn, @Param("year") int year, @Param("month") int month);

    @Query("SELECT m " +
        "FROM Mission m " +
        "WHERE 1 = 1 " +
        "AND m.childSn = :childSn " +
        "AND m.parentsSn = :parentsSn " +
        "AND m.status = :status " +
        "AND FUNCTION('YEAR', COALESCE(m.completeDate, m.createDate)) = :year " +
        "AND FUNCTION('MONTH', COALESCE(m.completeDate, m.createDate)) = :month " +
        "ORDER BY COALESCE(m.completeDate, m.createDate) DESC, m.id DESC")
    List<Mission> findParentsMissionsHistory(@Param("childSn") long childSn, @Param("parentsSn") long parentsSn, @Param("year") int year, @Param("month") int month, @Param("status") int status);

    @Modifying
    @Transactional
    @Query(value = "CALL update_mission_expiration()", nativeQuery = true)
    void updateMissionExpiration();
}
