package shinhan.server_common.notification.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import shinhan.server_common.notification.entity.Notification;

import java.time.LocalDateTime;

@Builder
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class NotificationFindAllResponse {
    private String notificationSerialNumber;
    private int functionCode; // 기능
    private String messageCode;
    private String sender; // 별명
    private LocalDateTime createDate;
    private Long childId;
    private String targetType;
    private String targetId;
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private LocalDateTime readAt;
    private Boolean actionRequired;

    public static NotificationFindAllResponse from(Notification notification, boolean pending) {
        return NotificationFindAllResponse.builder()
                .notificationSerialNumber(notification.getNotificationSerialNumber())
                .functionCode(notification.getFunctionCode())
                .messageCode(notification.getMessage())
                .sender(notification.getSender())
                .createDate(notification.getCreateDate())
                .childId(notification.getChildId())
                .targetType(notification.getTargetType())
                .targetId(notification.getTargetId())
                .readAt(notification.getReadAt())
                .actionRequired(notification.getTargetType() == null ? null : pending)
                .build();
    }
}
