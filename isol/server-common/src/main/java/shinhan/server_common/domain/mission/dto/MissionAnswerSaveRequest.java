package shinhan.server_common.domain.mission.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.*;

@Builder
@Getter
@AllArgsConstructor
@NoArgsConstructor
public class MissionAnswerSaveRequest {

    @NotNull(message = "미션을 선택해주세요.")
    private int id;
    @Positive(message = "아이 회원을 선택해주세요.")
    private long childSn;
    @Positive(message = "부모 회원을 선택해주세요.")
    private long parentsSn;
    @NotNull(message = "미션 요청에 응답해주세요.")
    private Boolean answer;

    public boolean isAnswer() {
        return Boolean.TRUE.equals(answer);
    }
}
