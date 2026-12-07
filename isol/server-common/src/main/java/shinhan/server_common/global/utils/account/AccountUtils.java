package shinhan.server_common.global.utils.account;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import shinhan.server_common.domain.account.entity.Account;
import shinhan.server_common.domain.account.repository.AccountRepository;
import shinhan.server_common.domain.account.service.AccountTransferService;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.exception.ErrorCode;

@Component
@RequiredArgsConstructor
public class AccountUtils {
    private final AccountRepository accountRepository;
    private final AccountTransferService transfers;

    public void transferMoneyByAccount(Account senderAccount, Account receiverAccount, Integer amount, Integer messageCode) {
        transfers.legacyMovement(senderAccount.getAccountNum(), receiverAccount.getAccountNum(), amount, messageCode);
    }

    public Account getAccountByAccountNum(String accountNum) {
        return accountRepository.findByAccountNum(accountNum)
                .orElseThrow(() -> new CustomException(ErrorCode.NOT_FOUND_ACCOUNT));
    }

    public Account getAccountByUserSerialNumberAndStatus(Long userSerialNumber, Integer status) {
        return accountRepository.findByUserSerialNumberAndStatus(userSerialNumber, status)
                .orElseThrow(() -> new CustomException(ErrorCode.NOT_FOUND_ACCOUNT));
    }
}
