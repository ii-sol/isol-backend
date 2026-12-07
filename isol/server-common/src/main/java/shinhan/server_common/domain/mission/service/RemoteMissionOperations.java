package shinhan.server_common.domain.mission.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.List;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriBuilder;
import shinhan.server_common.domain.mission.dto.MissionAnswerSaveRequest;
import shinhan.server_common.domain.mission.dto.MissionFindOneResponse;
import shinhan.server_common.domain.mission.dto.MissionSaveRequest;
import shinhan.server_common.notification.service.RequestNotice;

@Component
@ConditionalOnProperty(name = "isol.mission.remote-enabled", havingValue = "true")
class RemoteMissionOperations implements MissionOperations, MissionPendingNotices {
    static final String ROOT = "/internal/mission/v1";
    private final RestClient client;

    RemoteMissionOperations(@Value("${isol.mission.service.url}") String origin,
                            @Value("${isol.mission.service.key:}") String key,
                            @Value("${isol.mission.service.ssl-bundle:}") String bundle,
                            SslBundles bundles) {
        client = MissionServiceTransport.client(origin, bundle, bundles, MissionServiceCredential.HEADER, key);
    }

    @Override
    public MissionFindOneResponse detail(Actor actor, int id) {
        return get(uri -> actor(uri.path(ROOT + "/missions/{id}"), actor).build(id), MissionFindOneResponse.class);
    }

    @Override
    public List<MissionFindOneResponse> list(Actor actor, long childId, int firstStatus, int secondStatus) {
        return List.of(get(uri -> actor(uri.path(ROOT + "/missions"), actor).queryParam("childId", childId)
                .queryParam("firstStatus", firstStatus).queryParam("secondStatus", secondStatus).build(),
                MissionFindOneResponse[].class));
    }

    @Override
    public List<MissionFindOneResponse> history(Actor actor, long childId, int year, int month, Integer status) {
        return List.of(get(uri -> {
            UriBuilder query = actor(uri.path(ROOT + "/history"), actor).queryParam("childId", childId)
                    .queryParam("year", year).queryParam("month", month);
            if (status != null) query.queryParam("status", status);
            return query.build();
        }, MissionFindOneResponse[].class));
    }

    @Override
    public MissionFindOneResponse create(Actor actor, MissionSaveRequest request) {
        return exchange(client.post().uri(uri -> actor(uri.path(ROOT + "/missions"), actor).build()).body(request),
                MissionFindOneResponse.class);
    }

    @Override
    public MissionFindOneResponse answer(Actor actor, MissionAnswerSaveRequest request) {
        return exchange(client.put().uri(uri -> actor(uri.path(ROOT + "/missions"), actor).build()).body(request),
                MissionFindOneResponse.class);
    }

    @Override
    public List<RequestNotice> pending(long guardianId, List<Long> childIds) {
        if (childIds.isEmpty()) return List.of();
        return List.of(get(uri -> uri.path(ROOT + "/guardian/{guardianId}/pending").build(guardianId),
                RequestNotice[].class));
    }

    private static UriBuilder actor(UriBuilder uri, Actor actor) {
        return uri.queryParam("actorId", actor.id()).queryParam("role", actor.role());
    }

    private <T> T get(Function<UriBuilder, URI> url, Class<T> type) {
        return exchange(client.get().uri(url), type);
    }

    private static <T> T exchange(RestClient.RequestHeadersSpec<?> request, Class<T> type) {
        try {
            return request.exchange((outgoing, incoming) -> {
                var status = HttpStatus.resolve(incoming.getStatusCode().value());
                if (status == HttpStatus.OK) {
                    T response = incoming.bodyTo(type);
                    if (response != null) return response;
                }
                if (status == HttpStatus.BAD_REQUEST || status == HttpStatus.FORBIDDEN
                        || status == HttpStatus.NOT_FOUND || status == HttpStatus.CONFLICT) {
                    JsonNode error = incoming.bodyTo(JsonNode.class);
                    if (error != null) {
                        throw new ResponseStatusException(status, error.path("message").asText("미션 요청을 확인해 주세요."));
                    }
                }
                throw unavailable();
            });
        } catch (RestClientException unavailable) {
            throw unavailable();
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "미션에 잠시 연결할 수 없어요.");
    }
}
