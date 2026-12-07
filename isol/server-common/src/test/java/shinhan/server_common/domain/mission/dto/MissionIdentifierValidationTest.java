package shinhan.server_common.domain.mission.dto;

import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MissionIdentifierValidationTest {
    @Test
    void acceptsShortAndLongAccountSerialsForCreatingAndAnsweringMissions() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            for (long id : new long[]{10000L, 1234567890L}) {
                var request = MissionSaveRequest.builder().childSn(id).parentsSn(id + 1)
                        .content("심부름 하기").price(50000).build();
                var answer = MissionAnswerSaveRequest.builder().id(1).childSn(id).parentsSn(id + 1)
                        .answer(true).build();

                assertTrue(validator.validate(request).isEmpty());
                assertTrue(validator.validate(answer).isEmpty());
            }
            var invalidRequest = MissionSaveRequest.builder().childSn(0).parentsSn(-1)
                    .content("심부름 하기").price(50000).build();
            var invalidAnswer = MissionAnswerSaveRequest.builder().id(1).childSn(0).parentsSn(-1)
                    .answer(true).build();

            assertEquals(2, validator.validate(invalidRequest).size());
            assertEquals(2, validator.validate(invalidAnswer).size());
        }
    }
}
