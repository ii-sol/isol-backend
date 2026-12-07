package shinhan.server_common.domain.mission.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.With;
import lombok.extern.jackson.Jacksonized;

import java.sql.Timestamp;

@Getter
@AllArgsConstructor
@Builder
@Jacksonized
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class MissionFindOneResponse {

    private int id;
    private long childSn;
    private long parentsSn;
    private String content;
    private int price;
    private Timestamp createDate;
    @JsonInclude(JsonInclude.Include.ALWAYS)
    private Timestamp dueDate;
    @JsonInclude(JsonInclude.Include.ALWAYS)
    private Timestamp completeDate;
    private int status;
    @With
    private String rewardStatus;
    @With
    private String rewardReceiptId;
    @With
    private Boolean automaticReward;
}
