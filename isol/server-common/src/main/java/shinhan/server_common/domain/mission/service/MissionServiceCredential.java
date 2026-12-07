package shinhan.server_common.domain.mission.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public final class MissionServiceCredential {
    public static final String HEADER = "X-ISOL-Mission-Key";

    private MissionServiceCredential() {}

    public static boolean valid(String key) {
        return key != null && key.matches("[A-Za-z0-9_=-]{24,128}");
    }

    public static boolean matches(String expected, String supplied) {
        return valid(expected) && valid(supplied) && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                supplied.getBytes(StandardCharsets.US_ASCII));
    }
}
