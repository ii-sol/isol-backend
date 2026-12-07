package shinhan.server_common.global.config;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import shinhan.server_common.global.security.JwtService;

@SpringJUnitWebConfig(ApiCorsTest.Mvc.class)
class ApiCorsTest {
    @Autowired WebApplicationContext context;
    @Autowired JwtService tokens;

    @Test
    void registeredFrontendCanPreflightAnIdempotentWriteWithoutAnAccessToken() throws Exception {
        var security = context.getBean("springSecurityFilterChain", Filter.class);
        var mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        mvc.perform(options("/api/fixture")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "authorization, content-type, idempotency-key"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
        mvc.perform(options("/api/fixture").header("Origin", "https://unregistered.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(tokens);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import({WebSecurityConfig.class, MvcConfig.class, Fixture.class})
    static class Mvc {
        @Bean JwtService jwtService() { return mock(JwtService.class); }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }
    }

    @RestController
    static class Fixture {
        @PostMapping("/api/fixture") String post() { return "fixture"; }
    }
}
