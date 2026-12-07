package shinhan.server_common.domain.simulation.market;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Collator;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.Instrument;

@Component
final class MeritzInstrumentCatalog {
    private static final Charset MASTER_ENCODING = Charset.forName("MS949");
    private static final Set<String> US_VENUES = Set.of("OQ", "NY", "AX");
    private final Map<String, Entry> instruments;
    private final Supplier<Map<String, BigDecimal>> marketCaps;

    @Autowired
    MeritzInstrumentCatalog(@Value("${ISOL_MERITZ_MASTER_DIR:}") String masterDirectory,
            ObjectProvider<MarketCapitalization> capitalization) {
        this(masterDirectory, () -> {
            var feed = capitalization.getIfAvailable();
            return feed == null ? Map.of() : feed.published();
        });
    }

    MeritzInstrumentCatalog(String masterDirectory) {
        this(masterDirectory, Map::of);
    }

    MeritzInstrumentCatalog(String masterDirectory, Supplier<Map<String, BigDecimal>> marketCaps) {
        this.marketCaps = marketCaps;
        Map<String, Entry> entries = new LinkedHashMap<>();
        if (masterDirectory.isBlank()) {
            seed(entries);
        } else {
            Path directory = Path.of(masterDirectory);
            try {
                domestic(directory.resolve("mts_kospi_code.mst"), entries);
                domestic(directory.resolve("mts_kosdaq_code.mst"), entries);
                overseas(directory.resolve("mts_exst_code.mst"), entries);
            } catch (IOException exception) {
                throw new IllegalStateException("메리츠 종목정보 파일을 읽지 못했습니다.", exception);
            }
            for (String id : List.of("KR:KRX:005930", "KR:KRX:069500", "US:OQ:AAPL", "US:AX:SPY")) {
                if (!entries.containsKey(id)) {
                    throw new IllegalStateException("메리츠 종목정보 파일 형식 또는 범위를 확인해주세요.");
                }
            }
        }
        this.instruments = java.util.Collections.unmodifiableMap(entries);
    }

    Instrument instrument(String id) {
        Entry entry = instruments.get(id.toUpperCase(Locale.ROOT));
        if (entry == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "등록된 국내·미국 종목이 아닙니다.");
        }
        return entry.instrument();
    }

    List<Instrument> search(String query, String market, String assetType, int offset, int limit) {
        return search(query, market, assetType, offset, limit, "marketCap");
    }

    List<Instrument> search(String query, String market, String assetType, int offset, int limit, String sort) {
        String term = query.toUpperCase(Locale.ROOT).strip();
        if ((!market.isEmpty() && !Set.of("KR", "US").contains(market))
                || (!assetType.isEmpty() && !Set.of("STOCK", "ETF").contains(assetType))
                || !Set.of("marketCap", "name").contains(sort)
                || offset < 0 || limit < 1 || limit > 100 || term.length() > 80) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "종목 검색 조건을 확인해주세요.");
        }
        Map<String, BigDecimal> caps = marketCaps.get();
        Comparator<Ranked> byName = Comparator
                .<Ranked, String>comparing(row -> row.instrument().name(), Collator.getInstance(Locale.KOREAN))
                .thenComparing(row -> row.instrument().id());
        Comparator<Ranked> rank = sort.equals("name") ? byName : Comparator
                .comparing(Ranked::cap, Comparator.nullsLast(Comparator.reverseOrder())).thenComparing(byName);
        if (!term.isEmpty()) {
            rank = Comparator.<Ranked>comparingInt(row -> relevance(row.instrument(), term)).thenComparing(rank);
        }
        return instruments.values().stream()
                .filter(entry -> market.isEmpty() || entry.instrument().market().equals(market))
                .filter(entry -> assetType.isEmpty() || entry.instrument().assetType().equals(assetType))
                .filter(entry -> term.isEmpty() || entry.searchText().contains(term))
                .map(Entry::instrument)
                .map(instrument -> new Ranked(instrument, MarketCapitalization.rankedValue(caps, instrument)))
                .sorted(rank)
                .skip(offset).limit(limit)
                .map(row -> row.cap() == null ? row.instrument() : row.instrument().withMarketCap(row.cap()))
                .toList();
    }

    private static int relevance(Instrument instrument, String term) {
        if (instrument.symbol().equals(term) || instrument.name().toUpperCase(Locale.ROOT).equals(term)) return 0;
        if (instrument.symbol().startsWith(term) || instrument.name().toUpperCase(Locale.ROOT).startsWith(term)) return 1;
        return 2;
    }

    private static void domestic(Path path, Map<String, Entry> entries) throws IOException {
        try (var input = new BufferedInputStream(Files.newInputStream(path))) {
            var line = new ByteArrayOutputStream(120);
            for (int next; (next = input.read()) != -1; ) {
                if (next == '\n') {
                    domesticRow(line.toByteArray(), entries);
                    line.reset();
                } else {
                    line.write(next);
                }
            }
            if (line.size() != 0) {
                domesticRow(line.toByteArray(), entries);
            }
        }
    }

    private static void domesticRow(byte[] row, Map<String, Entry> entries) {
        if (row.length < 82) {
            return;
        }
        String symbol = new String(row, 0, 9, StandardCharsets.US_ASCII).strip();
        String name = new String(row, 21, 40, MASTER_ENCODING).strip();
        String type = new String(row, 80, 2, StandardCharsets.US_ASCII);
        if (symbol.matches("[0-9A-Z]{6}") && !name.isBlank() && Set.of("ST", "EF", "DR").contains(type)) {
            add(entries, "KR", "KRX", symbol, name, "", "EF".equals(type) ? "ETF" : "STOCK");
        }
    }

    private static void overseas(Path path, Map<String, Entry> entries) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(path, MASTER_ENCODING)) {
            for (String line; (line = reader.readLine()) != null; ) {
                String[] field = line.split("\u0060", -1);
                if (field.length < 5 || !US_VENUES.contains(field[0]) || !field[1].matches("[0-9A-Z.-]{1,15}")) {
                    continue;
                }
                String name = field[2].isBlank() ? field[3].strip() : field[2].strip();
                if (!name.isBlank() && Set.of("0", "1").contains(field[4])) {
                    add(entries, "US", field[0], field[1], name, field[3], "1".equals(field[4]) ? "ETF" : "STOCK");
                }
            }
        }
    }

    private static void seed(Map<String, Entry> entries) {
        add(entries, "KR", "KRX", "005930", "삼성전자", "Samsung Electronics", "STOCK");
        add(entries, "KR", "KRX", "000660", "SK하이닉스", "SK Hynix", "STOCK");
        add(entries, "KR", "KRX", "069500", "KODEX 200", "", "ETF");
        add(entries, "KR", "KRX", "360750", "TIGER 미국S&P500", "", "ETF");
        add(entries, "US", "OQ", "AAPL", "애플", "Apple", "STOCK");
        add(entries, "US", "OQ", "NVDA", "엔비디아", "NVIDIA", "STOCK");
        add(entries, "US", "OQ", "MSFT", "마이크로소프트", "Microsoft", "STOCK");
        add(entries, "US", "NY", "BRK.B", "버크셔 해서웨이 B", "Berkshire Hathaway", "STOCK");
        add(entries, "US", "AX", "SPY", "SPDR S&P 500 ETF", "State Street", "ETF");
        add(entries, "US", "OQ", "QQQ", "Invesco QQQ", "", "ETF");
        add(entries, "US", "AX", "VOO", "Vanguard S&P 500 ETF", "", "ETF");
    }

    private static void add(Map<String, Entry> entries, String market, String venue,
                            String symbol, String name, String english, String type) {
        String id = market + ":" + venue + ":" + symbol;
        var instrument = new Instrument(id, market, venue, symbol, name, market.equals("KR") ? "KRW" : "USD",
                type, id);
        entries.putIfAbsent(id, new Entry(instrument, (symbol + " " + name + " " + english).toUpperCase(Locale.ROOT)));
    }

    private record Entry(Instrument instrument, String searchText) {}
    private record Ranked(Instrument instrument, BigDecimal cap) {}
}
