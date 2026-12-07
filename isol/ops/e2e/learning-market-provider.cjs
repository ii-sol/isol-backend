// Generates a deterministic, read-only market provider for the disposable Compose stack.
const instruments = [
  { id: "KR:KRX:451060", market: "KR", venue: "KRX", symbol: "451060", name: "1Q K200액티브", currency: "KRW", assetType: "ETF" },
  { id: "US:AX:SPY", market: "US", venue: "AX", symbol: "SPY", name: "SPDR S&P 500 ETF", currency: "USD", assetType: "ETF" },
];
const seoulDate = new Intl.DateTimeFormat("sv-SE", {
  timeZone: "Asia/Seoul", year: "numeric", month: "2-digit", day: "2-digit",
}).format(new Date());

const lines = [":8082 {", "  header Content-Type application/json"];

function endpoint(path, data) {
  const body = JSON.stringify({ success: true, response: data })
    .replaceAll('"$NOW"', "{time.now.unix}");
  lines.push(`  respond ${path} ${JSON.stringify(body)} 200`);
}

endpoint("/api/v2/market/instruments", instruments);
endpoint("/internal/market/v1/usd-rate", { krwPerUsd: "1400.00", rateDate: seoulDate });

for (const instrument of instruments) {
  const base = "/api/v2/market/instruments/" + instrument.id;
  const price = instrument.currency === "KRW" ? "25940" : "95.25";
  const items = Array.from({ length: 12 }, (_, index) => {
    const date = new Date(Date.UTC(2025, 0, index + 1)).toISOString();
    return {
      startsAt: date,
      tradingDate: date.slice(0, 10),
      open: price,
      high: String(Number(price) + 1),
      low: String(Number(price) - 1),
      close: price,
      volume: String(10000 + index * 100),
    };
  });
  endpoint(base, instrument);
  const previousClose = instrument.currency === "KRW" ? "25840" : "94.25";
  endpoint(base + "/quote", { instrumentId: instrument.id, currency: instrument.currency, price, previousClose,
    changeAmount: instrument.currency === "KRW" ? "100" : "1",
    changePercent: instrument.currency === "KRW" ? "0.39" : "1.06",
    source: "MERITZ_REST", receivedAt: "$NOW", delayed: false });
  endpoint(base + "/extended-quote", instrument.market === "KR" ? { phase: "UNSUPPORTED", quote: null } : {
    phase: "AFTER",
    quote: { session: "AFTER", price: "95.75", changeAmount: "1.50", changePercent: "1.59",
      referencePrice: previousClose, reference: "SOURCE_PREVIOUS_CLOSE", observedAt: null,
      receivedAt: "$NOW", source: "MERITZ_REST_AFTER", delayed: true },
  });
  endpoint(base + "/candles", { items, source: "MERITZ_REST", delayed: false });
  endpoint(base + "/order-book", { instrumentId: instrument.id, currency: instrument.currency,
    asks: [{ price, quantity: 1 }, { price: String(Number(price) + 1), quantity: 100 }],
    bids: [{ price: String(Number(price) - 1), quantity: 1 }, { price: String(Number(price) - 2), quantity: 100 }],
    source: "MERITZ_REST", receivedAt: "$NOW", delayed: false });
  endpoint("/internal/market/v1/session/" + instrument.id, true);
}

lines.push('  respond `{"success":false,"error":{"message":"Fixture market endpoint not found"}}` 404', "}");
console.log(lines.join("\n"));
