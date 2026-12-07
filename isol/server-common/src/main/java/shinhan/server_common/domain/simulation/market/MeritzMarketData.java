package shinhan.server_common.domain.simulation.market;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.ConcurrentLruCache;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.simulation.market.MeritzReadClient.Endpoint;

@Service
public class MeritzMarketData implements MarketData {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmmss");
    private static final String SOURCE = "MERITZ_REST";
    private final MeritzInstrumentCatalog catalog;
    private final Clock clock;
    private final ConcurrentLruCache<Request, Snapshot> cache;

    @Autowired
    MeritzMarketData(MeritzInstrumentCatalog catalog, MeritzReadClient client) {
        this(catalog, client, Clock.systemUTC());
    }

    MeritzMarketData(MeritzInstrumentCatalog catalog, MeritzReadClient client, Clock clock) {
        this.catalog = catalog;
        this.clock = clock;
        this.cache = new ConcurrentLruCache<>(256,
                request -> new Snapshot(client.read(request.endpoint(), request.params()), clock.instant()));
    }

    public record Instrument(String id, String market, String venue, String symbol, String name,
                             String currency, String assetType, String logoKey) {}
    public record Level(String price, Long quantity) {}
    public record OrderBook(String instrumentId, String currency, List<Level> asks, List<Level> bids,
                            String source, Instant receivedAt, boolean delayed) {}
    public record FxRate(BigDecimal krwPerUsd, LocalDate rateDate) {}
    public record Quote(String instrumentId, String currency, String price, String source,
                        Instant receivedAt, boolean delayed) {}
    public record Candle(Instant startsAt, LocalDate tradingDate, String open, String high,
                         String low, String close, String volume) {}
    public record Candles(List<Candle> items, String source, boolean delayed) {}
    public record Capabilities(Instrument instrument, List<String> intervals, String source) {}

    @Override
    public Instrument instrument(String id) {
        return catalog.instrument(id);
    }

    @Override
    public List<Instrument> search(String query, String market, String assetType, int offset, int limit) {
        return catalog.search(query, market, assetType, offset, limit);
    }

    @Override
    public Quote quote(String id) {
        Instrument instrument = instrument(id);
        Snapshot result = read(domestic(instrument) ? Endpoint.KR_QUOTE : Endpoint.US_QUOTE, params(instrument), 3);
        JsonNode quote = first(result.data());
        BigDecimal price = positive(quote, "stck_prpr", "prpr");
        if (price == null || !matchesSymbol(quote, instrument, true)) {
            throw MeritzReadClient.unavailable("이 종목의 메리츠 현재가를 확인할 수 없습니다.");
        }
        return new Quote(instrument.id(), instrument.currency(), price.toPlainString(), SOURCE, result.receivedAt(),
                explicitDelay(quote));
    }

    @Override
    public OrderBook orderBook(String id) {
        Instrument instrument = instrument(id);
        Snapshot result = read(domestic(instrument) ? Endpoint.KR_BOOK : Endpoint.US_BOOK, params(instrument), 2);
        JsonNode book = first(result.data());
        if (!matchesSymbol(book, instrument, false)) {
            throw MeritzReadClient.unavailable("종목과 호가의 시장이 일치하지 않습니다.");
        }
        Instant sourceAt = bookTime(book, instrument, result.receivedAt());
        boolean delayed = explicitDelay(book) || sourceAt == null
                || sourceAt.isBefore(result.receivedAt().minusSeconds(30))
                || sourceAt.isAfter(result.receivedAt().plusSeconds(3));
        return new OrderBook(instrument.id(), instrument.currency(),
                levels(book, "askp", "seln_aspr_rsqn", false),
                levels(book, "bidp", "shnu_aspr_rsqn", true),
                SOURCE, result.receivedAt(), delayed);
    }

    @Override
    public void requireRegularSession(String id) {
        Instrument instrument = instrument(id);
        if (!domestic(instrument)) {
            JsonNode session = first(read(Endpoint.US_MARKET_HOURS,
                    Map.of("ovrs_stck_mrkt_tr_cls_code", "01"), 10).data());
            String status = text(session, "ovrs_mkop_cls_code");
            if (status.isEmpty()) {
                throw MeritzReadClient.unavailable("미국 정규장 상태를 확인하지 못했습니다.");
            }
            if (!status.equals("004")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "미국 정규장에서만 모의 주문할 수 있습니다.");
            }
            return;
        }
        JsonNode session = first(read(Endpoint.KR_MARKET_DAY, Map.of(), 30).data());
        LocalDate day = parseDate(text(session, "tday_bsdy"));
        LocalTime start;
        LocalTime end;
        try {
            start = LocalTime.parse(text(session, "sta_hour"), TIME);
            end = LocalTime.parse(text(session, "fin_hour"), TIME);
        } catch (DateTimeException invalid) {
            throw MeritzReadClient.unavailable("국내 정규장 시간을 확인하지 못했습니다.");
        }
        if (day == null || !start.isBefore(end)) {
            throw MeritzReadClient.unavailable("국내 정규장 시간을 확인하지 못했습니다.");
        }
        ZonedDateTime now = clock.instant().atZone(SEOUL);
        if (!now.toLocalDate().equals(day) || now.toLocalTime().isBefore(start) || !now.toLocalTime().isBefore(end)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "국내 정규장에서만 모의 주문할 수 있습니다.");
        }
    }

    @Override
    public Candles candles(String id, String interval) {
        Instrument instrument = instrument(id);
        if (!List.of("1d", "1m").contains(interval)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "차트 간격은 1d 또는 1m을 사용해주세요.");
        }
        boolean minute = interval.equals("1m");
        Endpoint endpoint;
        Map<String, String> parameters = new java.util.HashMap<>(params(instrument));
        if (minute) {
            endpoint = domestic(instrument) ? Endpoint.KR_MINUTES : Endpoint.US_MINUTES;
            parameters.put("hour_cls_code", "60");
        } else {
            endpoint = domestic(instrument) ? Endpoint.KR_DAILY : Endpoint.US_DAILY;
            parameters.put("mod_stpr_cls_code", "0");
            if (domestic(instrument)) {
                parameters.put("mrkt_div_code", "TJ");
                parameters.put("exch_use_yn", "Y");
            }
        }
        Snapshot result = read(endpoint, Map.copyOf(parameters), minute ? 12 : 60);
        NavigableMap<Instant, Candle> byTime = new TreeMap<>();
        LocalDate currentDomesticDate = null;
        if (minute && domestic(instrument) && missingDates(result.data())
                && regularKrxHours(result.receivedAt()) && !orderBook(id).delayed()) {
            currentDomesticDate = result.receivedAt().atZone(SEOUL).toLocalDate();
        }
        if (result.data().isArray()) {
            for (JsonNode row : result.data()) {
                Candle value = candle(row, instrument, minute, currentDomesticDate);
                if (value != null && !value.startsAt().isAfter(result.receivedAt())) {
                    byTime.put(value.startsAt(), value);
                }
            }
        }
        return new Candles(List.copyOf(byTime.values()), SOURCE, explicitDelay(first(result.data())));
    }

    @Override
    public FxRate usdRate() {
        LocalDate today = LocalDate.now(clock.withZone(SEOUL));
        for (int daysAgo = 0; daysAgo < 7; daysAgo++) {
            LocalDate day = today.minusDays(daysAgo);
            JsonNode result = read(Endpoint.FX_RATES, Map.of("stnd_date", day.format(DAY), "crcd", "USD"), 180).data();
            JsonNode item = first(result);
            if (!"USD".equals(text(item, "crcd"))) {
                continue;
            }
            BigDecimal rate = positive(item, "stnd_exrt");
            LocalDate published = parseDate(text(item, "tr_date"));
            if (rate != null && published != null && !published.isAfter(today)
                    && !published.isBefore(today.minusDays(6))) {
                return new FxRate(rate, published);
            }
        }
        throw MeritzReadClient.unavailable("최근 메리츠 달러 기준환율을 확인하지 못했습니다.");
    }

    private Snapshot read(Endpoint endpoint, Map<String, String> params, long seconds) {
        return cache.get(new Request(endpoint, params, clock.instant().getEpochSecond() / seconds));
    }

    private static Map<String, String> params(Instrument instrument) {
        return domestic(instrument)
                ? Map.of("mrkt_div_code", "J", "iscd", instrument.symbol())
                : Map.of("mrkt_div_code", "OV", "mrkt_cls_code", instrument.venue(),
                        "iscd", instrument.symbol(), "dely_rltm_cls_code", "0");
    }

    private static boolean domestic(Instrument instrument) {
        return instrument.market().equals("KR");
    }

    private static JsonNode first(JsonNode payload) {
        return payload.isArray() ? payload.path(0) : payload;
    }

    private static boolean matchesSymbol(JsonNode row, Instrument instrument, boolean required) {
        String symbol = text(row, "shrn_iscd", "iscd");
        if (symbol.isEmpty()) {
            return !required;
        }
        if (domestic(instrument) && symbol.length() == 7 && symbol.startsWith("A")) {
            symbol = symbol.substring(1);
        }
        return instrument.symbol().equalsIgnoreCase(symbol);
    }

    private static boolean explicitDelay(JsonNode row) {
        String flag = text(row, "dely_yn", "dely_rltm_cls_code");
        return flag.equals("Y") || flag.equals("1");
    }

    private static Instant bookTime(JsonNode row, Instrument instrument, Instant receivedAt) {
        boolean hasKoreanTime = !text(row, "korea_hour").isEmpty();
        ZoneId zone = domestic(instrument) || hasKoreanTime ? SEOUL : NEW_YORK;
        String time = domestic(instrument) ? text(row, "prpr_hour")
                : hasKoreanTime ? text(row, "korea_hour") : text(row, "acpl_hour");
        LocalDate date = parseDate(text(row, hasKoreanTime ? "korea_date" : "date"));
        try {
            LocalTime parsed = LocalTime.parse(time, TIME);
            ZonedDateTime received = receivedAt.atZone(zone);
            ZonedDateTime candidate = (date == null ? received.toLocalDate() : date).atTime(parsed).atZone(zone);
            if (date == null && candidate.toInstant().isAfter(receivedAt.plusSeconds(3))
                    && received.toLocalTime().isBefore(LocalTime.of(0, 1))) {
                candidate = candidate.minusDays(1);
            }
            return candidate.toInstant();
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    private static boolean missingDates(JsonNode rows) {
        for (JsonNode row : rows) {
            if (text(row, "date", "bsop_date", "stck_bsop_date").isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean regularKrxHours(Instant time) {
        var local = time.atZone(SEOUL);
        return local.getDayOfWeek().getValue() <= 5
                && !local.toLocalTime().isBefore(LocalTime.of(9, 0))
                && local.toLocalTime().isBefore(LocalTime.of(15, 30));
    }

    private static List<Level> levels(JsonNode row, String prefix, String alternateQuantity, boolean descending) {
        var result = new ArrayList<Level>();
        for (int index = 1; index <= 10; index++) {
            BigDecimal price = positive(row, prefix + index, index == 1 ? prefix : prefix + index);
            BigDecimal quantity = number(row, prefix + "_rsqn" + index, alternateQuantity + index);
            if (price != null && (quantity == null || quantity.signum() > 0)) {
                result.add(new Level(price.toPlainString(), safeQuantity(quantity)));
            }
        }
        Comparator<Level> byPrice = Comparator.comparing(level -> new BigDecimal(level.price()));
        result.sort(descending ? byPrice.reversed() : byPrice);
        return List.copyOf(result);
    }

    private static Long safeQuantity(BigDecimal value) {
        try {
            return value == null ? null : value.longValueExact();
        } catch (ArithmeticException invalid) {
            return null;
        }
    }

    private static Candle candle(JsonNode row, Instrument instrument, boolean minute, LocalDate currentDomesticDate) {
        ZoneId zone = domestic(instrument) ? SEOUL : NEW_YORK;
        Instant time;
        LocalDate date = parseDate(text(row, "date", "bsop_date", "stck_bsop_date"));
        try {
            if (minute) {
                String koreanDay = text(row, "korea_date");
                String koreanTime = text(row, "korea_hour");
                if (!domestic(instrument) && !koreanDay.isEmpty() && !koreanTime.isEmpty()) {
                    LocalDate sourceDay = parseDate(koreanDay);
                    if (sourceDay == null) {
                        return null;
                    }
                    time = sourceDay.atTime(LocalTime.parse(koreanTime, TIME)).atZone(SEOUL).toInstant();
                    date = time.atZone(zone).toLocalDate();
                } else {
                    date = date == null ? currentDomesticDate : date;
                    if (date == null) {
                        return null;
                    }
                    time = date.atTime(LocalTime.parse(text(row, "cntg_hour"), TIME)).atZone(zone).toInstant();
                }
            } else {
                if (date == null) {
                    return null;
                }
                time = date.atStartOfDay(zone).toInstant();
            }
        } catch (DateTimeException invalid) {
            return null;
        }
        BigDecimal open = positive(row, "oprc");
        BigDecimal high = positive(row, "hprc");
        BigDecimal low = positive(row, "lprc");
        BigDecimal close = positive(row, "stck_clpr", "prpr", "stck_prpr");
        if (open == null || high == null || low == null || close == null
                || high.compareTo(open.max(close)) < 0 || low.compareTo(open.min(close)) > 0) {
            return null;
        }
        BigDecimal volume = number(row, minute ? "cntg_vol" : "acml_vol");
        return new Candle(time, date, open.toPlainString(), high.toPlainString(), low.toPlainString(),
                close.toPlainString(), volume == null || volume.signum() < 0 ? null : volume.toPlainString());
    }

    private static LocalDate parseDate(String value) {
        try {
            return LocalDate.parse(value.replace("-", ""), DAY);
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    private static String text(JsonNode row, String... keys) {
        for (String key : keys) {
            String value = row.path(key).asText("").strip();
            if (!value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    private static BigDecimal number(JsonNode row, String... keys) {
        for (String key : keys) {
            String value = text(row, key).replace(",", "");
            if (value.matches("-?[0-9]{1,20}(\\.[0-9]{1,12})?")) {
                return new BigDecimal(value);
            }
        }
        return null;
    }

    private static BigDecimal positive(JsonNode row, String... keys) {
        BigDecimal value = number(row, keys);
        return value != null && value.signum() > 0 ? value : null;
    }

    private record Snapshot(JsonNode data, Instant receivedAt) {}
    private record Request(Endpoint endpoint, Map<String, String> params, long slot) {}
}
