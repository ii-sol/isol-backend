package shinhan.server_common.domain.account.service;

import java.time.YearMonth;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;

@Component
@Primary
@Profile("!account-writer")
@ConditionalOnProperty(name = "isol.account.service.reads-enabled", havingValue = "true")
class RemoteAccountReader implements AccountReader {
    private final RemoteAccountPosting transport;

    RemoteAccountReader(RemoteAccountPosting transport) {
        this.transport = transport;
    }

    @Override
    public Balance balance(long owner, int status) {
        return transport.read("/balances?owner={owner}&status={status}", Balance.class, owner, status);
    }

    @Override
    public History history(long owner, int status, YearMonth month) {
        return transport.read("/history?owner={owner}&status={status}&year={year}&month={month}", History.class,
                owner, status, month.getYear(), month.getMonthValue());
    }

    @Override
    public Receipt transferReceipt(long actor, String id) {
        return transport.read("/transfer-receipts/{id}?actor={actor}", Receipt.class, id, actor);
    }
}
