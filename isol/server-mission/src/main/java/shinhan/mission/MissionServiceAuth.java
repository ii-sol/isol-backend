package shinhan.mission;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import shinhan.server_common.domain.mission.service.MissionServiceCredential;

@Component
class MissionServiceAuth extends OncePerRequestFilter {
    private final String key;

    MissionServiceAuth(@Value("${isol.mission.service.key:}") String key) {
        if (!MissionServiceCredential.valid(key)) throw new IllegalArgumentException("A mission service credential is required");
        this.key = key;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!MissionServiceCredential.matches(key, request.getHeader(MissionServiceCredential.HEADER))) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        chain.doFilter(request, response);
    }
}
