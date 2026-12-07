package shinhan.server_common.notification.service;

import java.util.List;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;
import shinhan.server_common.notification.entity.Notification;
import shinhan.server_common.notification.mongo.NotificationRepository;

@Component
class NotificationStore {
    private final MongoTemplate mongo;
    private final NotificationRepository repository;

    NotificationStore(MongoTemplate mongo, NotificationRepository repository) {
        this.mongo = mongo;
        this.repository = repository;
    }

    Notification ensure(RequestNotice notice, String sender) {
        return save(notice, sender, false);
    }

    void reopen(RequestNotice notice, String sender) {
        save(notice, sender, true);
    }

    private Notification save(RequestNotice notice, String sender, boolean reopen) {
        Update data = new Update()
                .setOnInsert("notificationSerialNumber", notice.id())
                .setOnInsert("receiverSerialNumber", notice.guardianId())
                .setOnInsert("childId", notice.childId())
                .setOnInsert("targetType", notice.type().name())
                .setOnInsert("targetId", notice.targetId())
                .setOnInsert("functionCode", notice.type().functionCode)
                .setOnInsert("sender", sender)
                .setOnInsert("message", sender + notice.type().messageSuffix);
        if (reopen) {
            data.set("createDate", notice.createdAt()).unset("readAt").unset("dismissed");
        } else {
            data.setOnInsert("createDate", notice.createdAt());
        }
        return mongo.findAndModify(Query.query(Criteria.where("_id").is(notice.id())), data,
                FindAndModifyOptions.options().upsert(true).returnNew(true), Notification.class);
    }

    List<Notification> list(long receiver) {
        return repository.findAllByReceiverSerialNumber(receiver);
    }

    void markRead(long receiver, String id) {
        Query item = owned(receiver, id).addCriteria(Criteria.where("readAt").is(null));
        mongo.updateFirst(item, new Update().set("readAt", RequestNotice.now()), Notification.class);
    }

    void dismiss(long receiver, String id) {
        mongo.updateFirst(owned(receiver, id), new Update().set("dismissed", true), Notification.class);
    }

    void dismissAll(long receiver, List<String> pending) {
        mongo.updateMulti(Query.query(Criteria.where("receiverSerialNumber").is(receiver)
                        .and("notificationSerialNumber").nin(pending)),
                new Update().set("dismissed", true), Notification.class);
    }

    private static Query owned(long receiver, String id) {
        return Query.query(Criteria.where("receiverSerialNumber").is(receiver)
                .and("notificationSerialNumber").is(id).and("dismissed").ne(true));
    }
}
