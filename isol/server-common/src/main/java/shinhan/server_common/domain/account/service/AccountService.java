package shinhan.server_common.domain.account.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.dto.*;
import shinhan.server_common.domain.account.entity.Account;
import shinhan.server_common.domain.account.repository.AccountHistoryRepository;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.exception.ErrorCode;
import shinhan.server_common.global.utils.account.AccountUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class AccountService {

    private final AccountHistoryRepository accountHistoryRepository;
    private final AccountUtils accountUtils;
    private final AccountTransferService transfers;
    private final AccountAccess access;
    private final AccountPosting posting;
    private final AccountTransferLedger ledger;

    //계좌 생성하기
    public void createAccount(Long serialNumber, String phoneNumber, Integer status){

        String accountNum = makeAccountNumber(phoneNumber, status);
        posting.open(new AccountPosting.NewAccount(accountNum, serialNumber, status));
    }

    public AccountSetup prepareAccounts(long serialNumber, String phoneNumber, int... statuses) {
        try {
            for (int status : statuses) {
                if (ledger.findAccount(serialNumber, status).isEmpty()) {
                    createAccount(serialNumber, phoneNumber, status);
                }
            }
            return AccountSetup.READY;
        } catch (ResponseStatusException failure) {
            if (failure.getStatusCode().is4xxClientError()) return AccountSetup.NEEDS_REVIEW;
            return AccountSetup.PENDING;
        } catch (DataAccessException failure) {
            log.warn("Account setup deferred after {}", failure.getClass().getSimpleName());
            return AccountSetup.PENDING;
        } catch (CustomException failure) {
            if (failure.getErrorCode() == ErrorCode.INVALID_PHONE_NUMBER) return AccountSetup.NEEDS_REVIEW;
            throw failure;
        }
    }

    public enum AccountSetup {
        READY, PENDING, NEEDS_REVIEW
    }

    //계좌 개별 조회
    public AccountFindOneResponse findAccount(Long serialNumber, Integer status) {
        Account findAccount = accountUtils.getAccountByUserSerialNumberAndStatus(serialNumber, status);
        return AccountFindOneResponse.from(findAccount);
    }

    //계좌 내역 조회
    public List<AccountHistoryFindAllResponse> findAccountHistory(Long serialNumber, Integer year, Integer month, Integer status) {
        Account findAccount = accountUtils.getAccountByUserSerialNumberAndStatus(serialNumber, status);

        LocalDate start = LocalDate.of(year,month,1);
        LocalDate end = start.withDayOfMonth(start.lengthOfMonth());
        LocalDateTime startDateTime = start.atStartOfDay();
        LocalDateTime endDateTime = end.atTime(LocalTime.MAX);

        List<AccountHistoryFindAllResponse> findAccountHistories = accountHistoryRepository.findByAccountAndCreateDateBetween(findAccount.getAccountNum(), startDateTime, endDateTime)
                .stream()
                .map(history -> {
                            Account senderAccount = accountUtils.getAccountByAccountNum(history.getSenderAccountNum());
                            Account recieverAccount = accountUtils.getAccountByAccountNum(history.getReceiverAccountNum());
                            String senderName = access.historyName(senderAccount.getUserSerialNumber());
                            String recieverName = access.historyName(recieverAccount.getUserSerialNumber());

                            return AccountHistoryFindAllResponse.of(history, senderName, recieverName, findAccount.getAccountNum());
                        }
                ).toList();
        if (status != AccountTransferService.PARENT_SPENDING) return findAccountHistories;
        return ledger.guardianWelcomeHistory(serialNumber, findAccount.getId(), startDateTime, end.plusDays(1).atStartOfDay())
                .<List<AccountHistoryFindAllResponse>>map(credit -> {
                    var history = new ArrayList<>(findAccountHistories);
                    history.add(AccountHistoryFindAllResponse.welcomeCredit(findAccount.getId(), credit.amount(),
                            credit.balanceAfter(), credit.creditedAt()));
                    return history;
                }).orElse(findAccountHistories);
    }

    // 이체하기
    public AccountTransmitOneResponse transferMoney(Long loginUserSerialNumber, AccountTransmitOneRequest request) {
        return transfers.legacyTransfer(loginUserSerialNumber, request);
    }

    public AccountTransmitOneResponse transferMoney(
            Long loginUserSerialNumber, AccountTransmitOneRequest request, String key) {
        if (key == null) {
            return transferMoney(loginUserSerialNumber, request);
        }
        var result = transfers.transfer(loginUserSerialNumber, request.getSendStatus(),
                request.getReceiverAccountNum(), request.getAmount(), key);
        return new AccountTransmitOneResponse(result.receiverName(), result.amountWon(), result.senderBalanceWon());
    }

    public ChildAccountFindOneResponse findChildAccountForParent(long actor, long child) {
        access.requireLinkedParent(actor, child);
        return findChildAccount(child, 2);
    }

    public List<AccountHistoryFindAllResponse> findChildHistoryForParent(
            long actor, long child, Integer year, Integer month, Integer status) {
        access.requireLinkedParent(actor, child);
        return findAccountHistory(child, year, month, status);
    }

    //계좌 번호 형식 맞춰서 만들기
    private static String makeAccountNumber(String phoneNumber, Integer status) {

        // phoneNumber에서 하이픈을 제거하고 필요한 부분을 추출
        String[] phoneParts = phoneNumber.split("-");
        if (phoneParts.length != 3) {
            throw new CustomException(ErrorCode.INVALID_PHONE_NUMBER);
        }
        String accountSuffix = phoneParts[1] + "-" + phoneParts[2] + "-" + String.format("%02d", status);

        return "270-" + accountSuffix;
    }

    public ChildAccountFindOneResponse findChildAccount(Long childSerialNumber, int status) {
        Account findAccount = accountUtils.getAccountByUserSerialNumberAndStatus(childSerialNumber, status);
        return ChildAccountFindOneResponse.from(findAccount);
    }
}
