package shinhan.server_common.domain.account.service;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalDate;
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;

interface AccountPosting {
    Receipt post(Posting posting);

    Balances move(Movement movement);

    void open(NewAccount account);

    enum Operation { TRANSFER, PAYOUT, LOAN_FUNDS, LOAN_REPAYMENT }

    record AccountIdentity(int id, String number, long owner, int status) {}
    record Posting(long actor, Operation operation, String keyHash, String fingerprint, AccountIdentity from,
                   AccountIdentity to, String receiverName, int amount, int messageCode,
                   @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate dueDate) {
        Posting(long actor, Operation operation, String keyHash, String fingerprint, AccountIdentity from,
                AccountIdentity to, String receiverName, int amount, int messageCode) {
            this(actor, operation, keyHash, fingerprint, from, to, receiverName, amount, messageCode, null);
        }
    }
    record Movement(AccountIdentity from, AccountIdentity to, int amount, int messageCode) {}
    record NewAccount(String accountNumber, long owner, int status) {}
    record Balances(int sender, int receiver) {}
}
