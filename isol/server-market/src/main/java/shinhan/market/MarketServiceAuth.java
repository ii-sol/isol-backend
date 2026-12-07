package shinhan.market;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import shinhan.server_common.domain.simulation.market.MarketServiceIdentity;

@Component
class MarketServiceAuth extends OncePerRequestFilter {
    private final byte[] credential;

    MarketServiceAuth(@Value("${isol.market.service.key:}") String key) {
        if (!MarketServiceIdentity.valid(key)) {
            throw new IllegalArgumentException("A market service credential is required");
        }
        credential = key.getBytes(StandardCharsets.US_ASCII);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = request.getHeader(MarketServiceIdentity.HEADER);
        if (!MarketServiceIdentity.valid(key)
                || !MessageDigest.isEqual(credential, key.getBytes(StandardCharsets.US_ASCII))) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        chain.doFilter(request, response);
    }
}
