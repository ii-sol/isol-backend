package shinhan.server_common.domain.simulation.market;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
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
    private static final DateTimeFormatter SOURCE_TIME = TIME.withResolverStyle(ResolverStyle.STRICT);
    private static final String SOURCE = "MERITZ_REST";
    private static final int MAX_DAILY_PAGES = 5;
    private static final long DAILY_CONTINUATION_BUDGET_NANOS = Duration.ofMillis(1500).toNanos();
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
                request -> new Snapshot(client.page(request.endpoint(), request.params()), clock.instant()));
    }

    public record Instrument(String id, String market, String venue, String symbol, String name,
                             String currency, String assetType, String logoKey, String marketCapKrw) {
        public Instrument(String id, String market, String venue, String symbol, String name,
                String currency, String assetType, String logoKey) {
            this(id, market, venue, symbol, name, currency, assetType, logoKey, null);
        }

        Instrument withMarketCap(BigDecimal amount) {
            return new Instrument(id, market, venue, symbol, name, currency, assetType, logoKey,
                    amount.setScale(0, java.math.RoundingMode.HALF_UP).toPlainString());
        }
    }
    public record Level(String price, Long quantity) {}
    public record OrderBook(String instrumentId, String currency, List<Level> asks, List<Level> bids,
                            String source, Instant receivedAt, boolean delayed) {}
    public record FxRate(BigDecimal krwPerUsd, LocalDate rateDate) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Quote(String instrumentId, String currency, String price, String source,
                        Instant receivedAt, boolean delayed,
                        @JsonInclude(JsonInclude.Include.NON_NULL) String previousClose,
                        @JsonInclude(JsonInclude.Include.NON_NULL) String changeAmount,
                        @JsonInclude(JsonInclude.Include.NON_NULL) String changePercent) {
        public Quote(String instrumentId, String currency, String price, String source,
                Instant receivedAt, boolean delayed) {
            this(instrumentId, currency, price, source, receivedAt, delayed, null, null, null);
        }

        Quote withoutDetails() {
            return new Quote(instrumentId, currency, price, source, receivedAt, delayed);
        }
    }
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExtendedHours(String phase, ExtendedQuote quote) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExtendedQuote(String session, String price, String changeAmount, String changePercent,
                                String referencePrice, String reference, Instant observedAt, Instant receivedAt,
                                String source, boolean delayed) {}
    public record Candle(Instant startsAt, LocalDate tradingDate, String open, String high,
                         String low, String close, String volume) {}
    public record Candles(List<Candle> items, String source, boolean delayed) {}
    public record Capabilities(Instrument instrument, List<String> intervals, String source) {}

    @Override
    public Instrument instrument(String id) {
        return catalog.instrument(id);
    }

    @Override
    public List<Instrument> search(String query, String market, String assetType, int offset, int limit, String sort) {
        return catalog.search(query, market, assetType, offset, limit, sort);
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
        BigDecimal previousClose = positive(quote, domestic(instrument) ? "sdpr" : "prdy_clpr");
        PriceChange change = changeFromProvider(quote, price, previousClose, "");
        return new Quote(instrument.id(), instrument.currency(), price.toPlainString(), SOURCE, result.receivedAt(),
                explicitDelay(quote), decimal(change.reference()), decimal(change.amount()), decimal(change.percent()));
    }

    @Override
    public ExtendedHours extendedQuote(String id) {
        Instrument instrument = instrument(id);
        if (domestic(instrument)) {
            return new ExtendedHours(UsMarketSession.UNSUPPORTED.name(), null);
        }
        ZonedDateTime eastern = clock.instant().atZone(NEW_YORK);
        UsMarketSession phase = UsMarketSession.at(eastern);
        ExtendedQuote quote = switch (phase) {
            case PRE -> preMarketQuote(instrument, eastern.toLocalDate());
            case AFTER, CLOSED -> afterMarketQuote(instrument, eastern, phase == UsMarketSession.AFTER);
            default -> null;
        };
        return new ExtendedHours(phase.name(), quote);
    }

    private ExtendedQuote preMarketQuote(Instrument instrument, LocalDate easternDay) {
        long startedAt = System.nanoTime();
        Snapshot result = read(Endpoint.US_MINUTES, minuteParams(instrument), 12);
        Instant observedAt = null;
        JsonNode latest = null;
        for (JsonNode row : result.data()) {
            if (!matchesSymbol(row, instrument, false) || positive(row, "prpr") == null) {
                continue;
            }
            LocalDate koreanDay = parseDate(text(row, "korea_date"));
            if (koreanDay == null) {
                continue;
            }
            try {
                LocalTime koreanTime = LocalTime.parse(text(row, "korea_hour"), SOURCE_TIME);
                Instant barTime = koreanDay.atTime(koreanTime).atZone(SEOUL).toInstant();
                ZonedDateTime barEastern = barTime.atZone(NEW_YORK);
                if (barEastern.toLocalDate().equals(easternDay) && UsMarketSession.at(barEastern) == UsMarketSession.PRE
                        && !barTime.isAfter(result.receivedAt()) && (observedAt == null || barTime.isAfter(observedAt))) {
                    latest = row;
                    observedAt = barTime;
                }
            } catch (DateTimeException invalid) {
                // Undated or invalid rows cannot identify a pre-market trade.
            }
        }
        if (latest == null) {
            return null;
        }
        BigDecimal price = positive(latest, "prpr");
        // A second provider call fits the role's deadline only after a fast first read.
        LocalDate previousDay = UsMarketSession.previousTradingDay(easternDay);
        BigDecimal previous = previousDay != null && System.nanoTime() - startedAt < DAILY_CONTINUATION_BUDGET_NANOS
                ? regularCloseOn(recentUsDaily(instrument), instrument, previousDay) : null;
        PriceChange change = changeFromReference(price, previous);
        boolean delayed = explicitDelay(latest) || observedAt.isBefore(result.receivedAt().minusSeconds(180));
        return new ExtendedQuote("PRE", price.toPlainString(), decimal(change.amount()), decimal(change.percent()),
                decimal(previous), previous == null ? null : "REGULAR_PRICE", observedAt, result.receivedAt(),
                "MERITZ_REST_MINUTE", delayed);
    }

    private Iterable<JsonNode> recentUsDaily(Instrument instrument) {
        try {
            return read(Endpoint.US_DAILY, dailyParams(instrument), 60).data();
        } catch (ResponseStatusException error) {
            if (error.getStatusCode() != HttpStatus.SERVICE_UNAVAILABLE) {
                throw error;
            }
        }
        return List.of();
    }

    private static BigDecimal regularCloseOn(Iterable<JsonNode> rows, Instrument instrument, LocalDate tradingDay) {
        if (tradingDay == null) {
            return null;
        }
        for (JsonNode row : rows) {
            if (tradingDay.equals(candleDate(row)) && matchesSymbol(row, instrument, false)) {
                BigDecimal close = positive(row, "stck_clpr", "prpr", "stck_prpr");
                if (close != null) {
                    return close;
                }
            }
        }
        return null;
    }

    private ExtendedQuote afterMarketQuote(Instrument instrument, ZonedDateTime eastern, boolean active) {
        long startedAt = System.nanoTime();
        Snapshot result = read(Endpoint.US_AFTER_QUOTE, params(instrument), 12);
        JsonNode row = first(result.data());
        BigDecimal price = positive(row, "mkt_aft_prpr");
        if (price == null || !matchesSymbol(row, instrument, true)) {
            return null;
        }
        BigDecimal regularClose = null;
        LocalDate tradingDay = UsMarketSession.latestRegularCloseDate(eastern);
        if (tradingDay != null && System.nanoTime() - startedAt < DAILY_CONTINUATION_BUDGET_NANOS) {
            Iterable<JsonNode> rows = recentUsDaily(instrument);
            if (active || afterSnapshotMatchesDay(row, price, rows, instrument, tradingDay)) {
                regularClose = regularCloseOn(rows, instrument, tradingDay);
            }
        }
        PriceChange change = changeFromReference(price, regularClose);
        // Meritz returns a snapshot without the exchange time or trading date.
        return new ExtendedQuote("AFTER", price.toPlainString(), decimal(change.amount()), decimal(change.percent()),
                decimal(regularClose), regularClose == null ? null : "REGULAR_PRICE",
                null, result.receivedAt(), "MERITZ_REST_AFTER", explicitDelay(row));
    }

    private static boolean afterSnapshotMatchesDay(JsonNode row, BigDecimal price, Iterable<JsonNode> daily,
                                                    Instrument instrument, LocalDate tradingDay) {
        BigDecimal sourcePrevious = changeFromProvider(row, price, null, "mkt_aft_").reference();
        BigDecimal previous = regularCloseOn(daily, instrument, UsMarketSession.previousTradingDay(tradingDay));
        // Outside an active session, the undated row must corroborate the last session's prior close.
        return sourcePrevious != null && previous != null && sourcePrevious.compareTo(previous) == 0;
    }

    private static PriceChange changeFromProvider(JsonNode row, BigDecimal price, BigDecimal previous, String prefix) {
        if (previous != null) {
            return changeFromReference(price, previous);
        }
        String sign = text(row, prefix + "prdy_vrss_sign");
        BigDecimal amount = signedChange(row, prefix + "prdy_vrss", sign);
        BigDecimal percent = signedChange(row, prefix + "prdy_ctrt", sign);
        if (amount == null) {
            return new PriceChange(null, null, percent);
        }
        BigDecimal inferred = price.subtract(amount);
        if (inferred.signum() <= 0) {
            return new PriceChange(null, null, null);
        }
        return percent == null ? changeFromReference(price, inferred) : new PriceChange(inferred, amount, percent);
    }

    private static PriceChange changeFromReference(BigDecimal price, BigDecimal reference) {
        if (reference == null) {
            return new PriceChange(null, null, null);
        }
        BigDecimal amount = price.subtract(reference);
        BigDecimal percent = amount.movePointRight(2).divide(reference, 4, RoundingMode.HALF_UP);
        return new PriceChange(reference, amount, percent);
    }

    private static BigDecimal signedChange(JsonNode row, String key, String sign) {
        BigDecimal value = number(row, key);
        if (value == null || value.signum() == 0) {
            return value;
        }
        return switch (sign) {
            case "1", "2" -> value.signum() > 0 ? value : null;
            case "4", "5" -> value.abs().negate();
            case "3" -> null;
            default -> value.signum() < 0 || text(row, key).startsWith("+") ? value : null;
        };
    }

    private static String decimal(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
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
        if (!minute) {
            return dailyCandles(instrument);
        }
        Snapshot result = read(domestic(instrument) ? Endpoint.KR_MINUTES : Endpoint.US_MINUTES,
                minuteParams(instrument), 12);
        NavigableMap<Instant, Candle> byTime = new TreeMap<>();
        LocalDate today = result.receivedAt().atZone(SEOUL).toLocalDate();
        LocalDate inferredDay = domestic(instrument) && missingDates(result.data())
                ? domesticMinuteDate(instrument, today) : null;
        boolean delayed = explicitDelay(first(result.data())) || (inferredDay != null && inferredDay.isBefore(today));
        Instant previousInferredTime = null;
        if (result.data().isArray()) {
            for (JsonNode row : result.data()) {
                boolean undated = domestic(instrument) && candleDate(row) == null;
                Candle value = candle(row, instrument, minute, inferredDay);
                if (value == null || value.startsAt().isAfter(result.receivedAt())) {
                    continue;
                }
                if (undated) {
                    // Meritz sends newest first. A jump forward in clock time indicates an older session.
                    if (previousInferredTime != null && value.startsAt().isAfter(previousInferredTime)) {
                        inferredDay = null;
                        continue;
                    }
                    previousInferredTime = value.startsAt();
                }
                byTime.putIfAbsent(value.startsAt(), value);
            }
        }
        return new Candles(List.copyOf(byTime.values()), SOURCE, delayed);
    }

    private Candles dailyCandles(Instrument instrument) {
        long startedAt = System.nanoTime();
        Endpoint endpoint = dailyEndpoint(instrument);
        Map<String, String> parameters = dailyParams(instrument);
        Snapshot result = read(endpoint, parameters, 60);
        NavigableMap<Instant, Candle> byTime = new TreeMap<>();
        var visited = new HashSet<String>();
        boolean delayed = explicitDelay(first(result.data()));
        for (int page = 1; page <= MAX_DAILY_PAGES && result.data().isArray(); page++) {
            for (JsonNode row : result.data()) {
                Candle value = candle(row, instrument, false, null);
                if (value != null && !value.startsAt().isAfter(result.receivedAt())) {
                    byTime.putIfAbsent(value.startsAt(), value);
                }
            }
            String next = result.page().nextKey();
            // Leave room for one provider timeout inside the role service's 7-second read deadline.
            if (page == MAX_DAILY_PAGES || result.data().isEmpty() || next.isEmpty() || !visited.add(next)
                    || System.nanoTime() - startedAt >= DAILY_CONTINUATION_BUDGET_NANOS) {
                break;
            }
            var continuation = new HashMap<>(parameters);
            continuation.put("tr_cont", "1");
            continuation.put("tr_cont_key", next);
            try {
                result = read(endpoint, Map.copyOf(continuation), 60);
            } catch (ResponseStatusException unavailable) {
                if (unavailable.getStatusCode() != HttpStatus.SERVICE_UNAVAILABLE || byTime.isEmpty()) {
                    throw unavailable;
                }
                break;
            }
        }
        return new Candles(List.copyOf(byTime.values()), SOURCE, delayed);
    }

    private LocalDate domesticMinuteDate(Instrument instrument, LocalDate today) {
        try {
            JsonNode daily = read(dailyEndpoint(instrument), dailyParams(instrument), 60).data();
            LocalDate latest = null;
            for (JsonNode row : daily) {
                LocalDate date = candleDate(row);
                if (date != null && !date.isAfter(today) && (latest == null || date.isAfter(latest))) {
                    latest = date;
                }
            }
            if (today.equals(latest)) {
                return today;
            }
            JsonNode marketDay = first(read(Endpoint.KR_MARKET_DAY, Map.of(), 30).data());
            LocalDate tradingDay = parseDate(text(marketDay, "tday_bsdy"));
            return tradingDay != null && tradingDay.equals(latest) ? latest : null;
        } catch (ResponseStatusException unavailable) {
            if (unavailable.getStatusCode() != HttpStatus.SERVICE_UNAVAILABLE) {
                throw unavailable;
            }
            return null;
        }
    }

    private static Endpoint dailyEndpoint(Instrument instrument) {
        return domestic(instrument) ? Endpoint.KR_DAILY : Endpoint.US_DAILY;
    }

    private static Map<String, String> minuteParams(Instrument instrument) {
        var parameters = new HashMap<>(params(instrument));
        parameters.put("hour_cls_code", "60");
        return Map.copyOf(parameters);
    }

    private static Map<String, String> dailyParams(Instrument instrument) {
        var parameters = new HashMap<>(params(instrument));
        parameters.put("mod_stpr_cls_code", "0");
        if (domestic(instrument)) {
            parameters.put("mrkt_div_code", "TJ");
            parameters.put("exch_use_yn", "Y");
        }
        return Map.copyOf(parameters);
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
            if (candleDate(row) == null) {
                return true;
            }
        }
        return false;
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
        LocalDate date = candleDate(row);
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

    private static LocalDate candleDate(JsonNode row) {
        return parseDate(text(row, "date", "bsop_date", "stck_bsop_date"));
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
            if (value.matches("[+-]?[0-9]{1,20}(\\.[0-9]{1,12})?")) {
                return new BigDecimal(value);
            }
        }
        return null;
    }

    private static BigDecimal positive(JsonNode row, String... keys) {
        BigDecimal value = number(row, keys);
        return value != null && value.signum() > 0 ? value : null;
    }

    private record Snapshot(MeritzReadClient.Page page, Instant receivedAt) {
        JsonNode data() {
            return page.data();
        }
    }
    private record Request(Endpoint endpoint, Map<String, String> params, long slot) {}
    private record PriceChange(BigDecimal reference, BigDecimal amount, BigDecimal percent) {}
}
