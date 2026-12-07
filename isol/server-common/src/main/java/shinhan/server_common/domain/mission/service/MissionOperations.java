package shinhan.server_common.domain.mission.service;

import java.util.List;
import org.apache.coyote.BadRequestException;
import shinhan.server_common.domain.mission.dto.MissionAnswerSaveRequest;
import shinhan.server_common.domain.mission.dto.MissionFindOneResponse;
import shinhan.server_common.domain.mission.dto.MissionSaveRequest;

public interface MissionOperations {
    MissionFindOneResponse detail(Actor actor, int id);

    List<MissionFindOneResponse> list(Actor actor, long childId, int firstStatus, int secondStatus);

    List<MissionFindOneResponse> history(Actor actor, long childId, int year, int month, Integer status);

    MissionFindOneResponse create(Actor actor, MissionSaveRequest request);

    MissionFindOneResponse answer(Actor actor, MissionAnswerSaveRequest request) throws BadRequestException;

    enum Role { CHILD, GUARDIAN }

    record Actor(long id, Role role) {
        public static Actor child(long id) {
            return new Actor(id, Role.CHILD);
        }

        public static Actor guardian(long id) {
            return new Actor(id, Role.GUARDIAN);
        }
    }
}
