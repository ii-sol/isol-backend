package shinhan.server_common.domain.user.dto;

import org.junit.jupiter.api.Test;
import shinhan.server_common.global.config.ObjectMapperConfig;

import java.sql.Date;

import static org.assertj.core.api.Assertions.assertThat;

class UserUpdateRequestTest {
    @Test
    void readsProfileEditsUsingTheDeployedObjectMapper() throws Exception {
        var request = new ObjectMapperConfig().objectMapper().readValue("""
                {"name":"테스트","phoneNum":"010-0000-4601","birthDate":"2000-02-29","profileId":2}
                """, UserUpdateRequest.class);

        assertThat(request.getName()).isEqualTo("테스트");
        assertThat(request.getPhoneNum()).isEqualTo("010-0000-4601");
        assertThat(request.getBirthDate()).isEqualTo(Date.valueOf("2000-02-29"));
        assertThat(request.getProfileId()).isEqualTo(2);
    }
}
