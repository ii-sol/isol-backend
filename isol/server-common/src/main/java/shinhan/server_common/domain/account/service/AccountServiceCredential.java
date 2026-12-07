package shinhan.server_common.domain.account.service;

import java.nio.charset.StandardCharsets;

public final class AccountServiceCredential {
    public static final String HEADER = "X-ISOL-Account-Key";

    private AccountServiceCredential() {}

    public static boolean valid(String key) {
        return key != null && key.matches("[A-Za-z0-9_=-]{24,128}");
    }

    public static byte[] bytes(String key) {
        return key.getBytes(StandardCharsets.US_ASCII);
    }
}
