package shinhan.server_common.domain.simulation.market;

public final class MarketServiceIdentity {
    public static final String HEADER = "X-ISOL-Market-Key";

    private MarketServiceIdentity() {}

    public static boolean valid(String key) {
        return key != null && key.matches("[A-Za-z0-9_=-]{24,128}");
    }
}
