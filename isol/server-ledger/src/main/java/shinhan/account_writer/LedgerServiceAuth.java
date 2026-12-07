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

    LedgerServiceAuth(@Value("${isol.account.service.key:}") String key) {
        if (!AccountServiceCredential.valid(key)) {
            throw new IllegalArgumentException("An account service credential is required");
        }
        credential = AccountServiceCredential.bytes(key);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = request.getHeader(AccountServiceCredential.HEADER);
        if (!AccountServiceCredential.valid(key) || !MessageDigest.isEqual(credential, AccountServiceCredential.bytes(key))) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        chain.doFilter(request, response);
    }
}
