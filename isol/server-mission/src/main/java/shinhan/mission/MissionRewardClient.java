package shinhan.mission;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;
import shinhan.server_common.domain.mission.service.MissionServiceTransport;

@Component
class MissionRewardClient {
    private final RestClient client;

    MissionRewardClient(@Value("${isol.account.service.url}") String origin,
                        @Value("${isol.account.service.ssl-bundle:}") String bundle,
                        @Value("${isol.account.reward.key:}") String key,
                        SslBundles ssl) {
        client = MissionServiceTransport.client(origin, bundle, ssl, "X-ISOL-Mission-Reward-Key", key);
    }

    Receipt pay(MissionOutbox.Reward reward) {
        var body = new Command(reward.missionId(), reward.parentId(), reward.childId(), reward.amountWon(), reward.childName());
        return client.post().uri("/internal/account/v1/mission-rewards").body(body).exchange((request, response) -> {
            if (response.getStatusCode().is2xxSuccessful()) {
                Receipt receipt = response.bodyTo(Receipt.class);
                if (receipt != null && "SUCCEEDED".equals(receipt.status()) && receipt.amountWon() == reward.amountWon()
                        && receipt.id() != null && !receipt.id().isBlank()) return receipt;
                throw new RestClientException("The ledger did not report a settled mission reward");
            }
            if (response.getStatusCode().value() == HttpStatus.CONFLICT.value()) {
                JsonNode failure = response.bodyTo(JsonNode.class);
                if (failure != null && "INSUFFICIENT_BALANCE".equals(failure.path("code").asText())) {
                    throw new InsufficientBalance();
                }
            }
            throw new RestClientException("The ledger did not confirm the mission reward");
        });
    }

    record Command(int missionId, long parentId, long childId, int amountWon, String receiverName) {}

    static class InsufficientBalance extends RuntimeException {}
}
