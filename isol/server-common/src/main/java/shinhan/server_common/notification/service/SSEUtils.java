package shinhan.server_common.notification.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import shinhan.server_common.notification.dto.NotificationFindAllResponse;
import shinhan.server_common.notification.entity.Notification;
import shinhan.server_common.notification.mongo.NotificationRepository;

import java.io.IOException;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;


@Slf4j
@Component
@RequiredArgsConstructor
public class SSEUtils {

    private final Map<Long, SseEmitter> sseEmitters = new ConcurrentHashMap<>();
    private final NotificationRepository notificationRepository;

    //SSE에 등록
    public SseEmitter subscribe(Long serialNumber) {
        SseEmitter emitter = new SseEmitter(7200000L);// 2시간 타임아웃
        emitter.onCompletion(() -> sseEmitters.remove(serialNumber, emitter));
        emitter.onTimeout(() -> sseEmitters.remove(serialNumber, emitter));
        emitter.onError(error -> sseEmitters.remove(serialNumber, emitter));
        SseEmitter previous = sseEmitters.put(serialNumber, emitter);
        if (previous != null) previous.complete();

        return emitter;
    }

    //알람 보내기 => message는 각자 자기 도메인에서 MessageHandler.getMessage(여러 인수들); 해서 나온거 가져오기
    public void sendNotification(Long receiverSerialNumber, String senderName, Integer functionCode, String message){
        SseEmitter emitter = sseEmitters.get(receiverSerialNumber);
        Notification savedNotification = saveNotification(receiverSerialNumber, senderName, functionCode, message);
        if (emitter == null) return;
        try {
            emitter.send(SseEmitter.event().name("notification").data(savedNotification));
        } catch (IOException | IllegalStateException disconnected) {
            sseEmitters.remove(receiverSerialNumber, emitter);
            log.debug("SSE delivery deferred to notification history");
        }

    }


    //private : 알림 저장하기
    private Notification saveNotification(Long serialNumber, String senderName, Integer functionCode, String message){

        Notification notification = Notification.builder()
                .receiverSerialNumber(serialNumber)
                .sender(senderName)
                .functionCode(functionCode)
                .message(message)
                .createDate(ZonedDateTime.now(ZoneId.of("Asia/Seoul")).toLocalDateTime())
                .build();

        //notification 몽고 디비에 저장
        notificationRepository.save(notification);

        return notification;

    }

    //알람 전체 조회
    public List<NotificationFindAllResponse> findAllNotifications(Long receiverSerialNumber) {
        return notificationRepository.findAllByReceiverSerialNumber(receiverSerialNumber)
                .stream().map(notification -> {
                    return NotificationFindAllResponse.from(notification);
                })
                .toList();
    }

    //알람 개별 삭제
    public void deleteNotification(String notificationSerialNumber, long receiverSerialNumber) {
        notificationRepository.deleteByNotificationSerialNumberAndReceiverSerialNumber(notificationSerialNumber, receiverSerialNumber);
    }

    //알람 전체 삭제
    public void deleteAllNotifications(Long receiverSerialNumber){
        notificationRepository.deleteByReceiverSerialNumber(receiverSerialNumber);
    }

}
