package shinhan.server_common.notification.service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Locale;

public record RequestNotice(Type type, String targetId, long childId, long guardianId, LocalDateTime createdAt) {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    public static LocalDateTime seoulTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, SEOUL);
    }

    public static LocalDateTime now() {
        return LocalDateTime.now(SEOUL);
    }

    String id() {
        return type.name().toLowerCase(Locale.ROOT) + ":" + targetId;
    }

    public enum Type {
        ALLOWANCE_REQUEST(3, "님이 용돈을 요청했어요."),
        MISSION_REQUEST(4, "님이 미션을 요청했어요."),
        MISSION_COMPLETION(4, "님이 미션 완료 확인을 요청했어요."),
        LOAN_REQUEST(5, "님이 대출을 신청했어요."),
        INVESTMENT_ORDER(6, "님이 모의투자 매수 승인을 요청했어요.");

        final int functionCode;
        final String messageSuffix;

        Type(int functionCode, String messageSuffix) {
            this.functionCode = functionCode;
            this.messageSuffix = messageSuffix;
        }
    }
}
