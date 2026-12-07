package shinhan.account_writer;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import shinhan.server_common.domain.account.service.AccountServiceCredential;

@Component
class LedgerServiceAuth extends OncePerRequestFilter {
    private final byte[] credential;
    private final byte[] rewardCredential;

    LedgerServiceAuth(@Value("${isol.account.service.key:}") String key,
                      @Value("${isol.account.reward.key:}") String rewardKey) {
        if (!AccountServiceCredential.valid(key)) {
            throw new IllegalArgumentException("An account service credential is required");
        }
        if (!rewardKey.isBlank() && (!AccountServiceCredential.valid(rewardKey) || key.equals(rewardKey))) {
            throw new IllegalArgumentException("The mission reward credential must be valid and distinct");
        }
        credential = AccountServiceCredential.bytes(key);
        rewardCredential = rewardKey.isBlank() ? null : AccountServiceCredential.bytes(rewardKey);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean reward = "POST".equals(request.getMethod()) && AccountServiceCredential.MISSION_REWARD_PATH.equals(
                request.getRequestURI());
        String key = request.getHeader(reward ? AccountServiceCredential.MISSION_REWARD_HEADER : AccountServiceCredential.HEADER);
        byte[] expected = reward ? rewardCredential : credential;
        if (expected == null || !AccountServiceCredential.valid(key)
                || !MessageDigest.isEqual(expected, AccountServiceCredential.bytes(key))) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        if (reward) request.setAttribute(AccountServiceCredential.MISSION_REWARD_AUTHORIZED, true);
        chain.doFilter(request, response);
    }
}
