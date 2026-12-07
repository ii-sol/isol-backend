package shinhan.server_common.domain.simulation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import shinhan.server_common.notification.service.RequestNotice;

import static shinhan.server_common.domain.simulation.SimulationModels.*;

@Repository
class SimulationLedger {
    private static final BigDecimal STARTING_KRW = new BigDecimal("1000000");
    private static final String EXCHANGES = """
            SELECT e.id AS exchange_id, e.created_at, q.*
            FROM simulation_exchange e JOIN simulation_fx_quote q ON e.quote_id = q.id
            """;
    private static final String ORDERS = """
            SELECT o.*, c.limit_price
            FROM simulation_order o LEFT JOIN simulation_order_price_condition c ON c.preview_id = o.preview_id
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;

    SimulationLedger(@Qualifier("investDataSource") DataSource dataSource, ObjectMapper json) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.json = json;
    }

    <T> T locked(long childId, Instant now, Supplier<T> work) {
        return transaction.execute(status -> {
            if (first("SELECT child_id FROM simulation_account WHERE child_id = ? FOR UPDATE",
                    (r, n) -> r.getLong(1), childId).isEmpty()) {
                initialize(childId, now);
                jdbc.queryForObject("SELECT child_id FROM simulation_account WHERE child_id = ? FOR UPDATE",
                        Long.class, childId);
            }
            return work.get();
        });
    }

    List<RequestNotice> pendingNotices(long guardian, List<Long> children, Instant now) {
        String subjects = String.join(",", Collections.nCopies(children.size(), "?"));
        List<Object> parameters = new ArrayList<>();
        parameters.add(guardian);
        parameters.add(OrderRow.approvalCutoff(now).toEpochMilli());
        parameters.addAll(children);
        return jdbc.query("""
                SELECT id, child_id, created_at FROM simulation_order
                WHERE parent_id = ? AND status = 'AWAITING_APPROVAL' AND created_at > ? AND child_id IN (%s)
                """.formatted(subjects), (result, index) -> new RequestNotice(RequestNotice.Type.INVESTMENT_ORDER,
                result.getString("id"), result.getLong("child_id"), guardian,
                RequestNotice.seoulTime(Instant.ofEpochMilli(result.getLong("created_at")))), parameters.toArray());
    }

    private void initialize(long childId, Instant now) {
        try {
            jdbc.update("INSERT INTO simulation_account (child_id) VALUES (?)", childId);
        } catch (DuplicateKeyException raced) {
            // Another request opened this same virtual wallet.
            return;
        }
        jdbc.update("INSERT INTO simulation_balance (child_id, currency, available) VALUES (?, ?, ?)",
                childId, Currency.KRW.name(), STARTING_KRW);
        jdbc.update("INSERT INTO simulation_balance (child_id, currency, available) VALUES (?, ?, 0)",
                childId, Currency.USD.name());
        journal(childId, "ACCOUNT_OPEN", "initial", Currency.KRW, STARTING_KRW, now);
    }

    List<Balance> balances(long childId) {
        return jdbc.query("SELECT currency, available FROM simulation_balance WHERE child_id = ? ORDER BY currency",
                (r, n) -> new Balance(Currency.valueOf(r.getString("currency")), amount(r.getBigDecimal("available"))),
                childId);
    }

    BigDecimal available(long childId, Currency currency) {
        return jdbc.queryForObject("SELECT available FROM simulation_balance WHERE child_id = ? AND currency = ?",
                BigDecimal.class, childId, currency.name());
    }

    void adjustCash(long childId, Currency currency, BigDecimal delta, String eventType, String eventId, Instant now) {
        int changes = jdbc.update("""
                UPDATE simulation_balance SET available = available + ?
                WHERE child_id = ? AND currency = ? AND available + ? >= 0
                """, delta, childId, currency.name(), delta);
        if (changes != 1) {
            throw conflict("가상 잔액이 부족해요.");
        }
        journal(childId, eventType, eventId, currency, delta, now);
    }

    private void journal(long childId, String type, String id, Currency currency, BigDecimal delta, Instant now) {
        jdbc.update("""
                INSERT INTO simulation_journal_entry
                (child_id, event_type, event_id, currency, amount_delta, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, childId, type, id, currency.name(), delta, now.toEpochMilli());
    }

    List<Position> positions(long childId) {
        return jdbc.query("""
                SELECT * FROM simulation_position WHERE child_id = ? AND quantity > 0 ORDER BY instrument_id
                """, (r, n) -> positionRow(r).view(), childId);
    }

    Optional<PositionRow> position(long childId, String instrumentId) {
        return first("SELECT * FROM simulation_position WHERE child_id = ? AND instrument_id = ?",
                (r, n) -> positionRow(r), childId, instrumentId);
    }

    void setPosition(long childId, PositionRow position) {
        int updated = jdbc.update("""
                UPDATE simulation_position SET instrument_name = ?, currency = ?, quantity = ?, average_price = ?
                WHERE child_id = ? AND instrument_id = ?
                """, position.name(), position.currency().name(), position.quantity(), position.averagePrice(),
                childId, position.instrumentId());
        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO simulation_position
                    (child_id, instrument_id, instrument_name, currency, quantity, average_price)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, childId, position.instrumentId(), position.name(), position.currency().name(),
                    position.quantity(), position.averagePrice());
        }
    }

    void saveQuote(FxQuoteRow row) {
        jdbc.update("""
                INSERT INTO simulation_fx_quote
                (id, child_id, from_currency, to_currency, from_amount, to_amount, fx_rate, rate_date, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, row.id(), row.childId(), row.from().name(), row.to().name(), row.fromAmount(), row.toAmount(),
                row.rate(), Date.valueOf(row.rateDate()), row.expiresAt().toEpochMilli());
    }

    FxQuoteRow quote(long childId, String id) {
        return first("SELECT * FROM simulation_fx_quote WHERE child_id = ? AND id = ?",
                (r, n) -> quoteRow(r), childId, id).orElseThrow(() -> notFound("환전 견적을 찾을 수 없어요."));
    }

    boolean quoteUsed(long childId, String id) {
        return first("SELECT id FROM simulation_exchange WHERE child_id = ? AND quote_id = ?",
                (r, n) -> r.getString(1), childId, id).isPresent();
    }

    void saveExchange(String exchangeId, FxQuoteRow quote, Instant now) {
        jdbc.update("INSERT INTO simulation_exchange (id, child_id, quote_id, created_at) VALUES (?, ?, ?, ?)",
                exchangeId, quote.childId(), quote.id(), now.toEpochMilli());
    }

    List<Exchange> exchanges(long childId) {
        return jdbc.query(EXCHANGES + " WHERE e.child_id = ? ORDER BY e.created_at DESC, e.id DESC LIMIT 100",
                (r, n) -> exchangeRow(r).view(), childId);
    }

    List<Exchange> exchangesBetween(long childId, Instant start, Instant end) {
        return jdbc.query(EXCHANGES + " WHERE e.child_id = ? AND e.created_at >= ? AND e.created_at < ?",
                (r, n) -> exchangeRow(r).view(), childId, start.toEpochMilli(), end.toEpochMilli());
    }

    List<Order> fillsBetween(long childId, Instant start, Instant end) {
        return jdbc.query(ORDERS + """
                WHERE o.child_id = ? AND o.status = 'FILLED' AND o.filled_at >= ? AND o.filled_at < ?
                """, (r, n) -> orderRow(r).view(childId, end), childId, start.toEpochMilli(), end.toEpochMilli());
    }

    ExchangeRow exchange(String id) {
        return first(EXCHANGES + " WHERE e.id = ?", (r, n) -> exchangeRow(r), id)
                .orElseThrow(() -> notFound("모의 환전 내역을 찾을 수 없어요."));
    }

    void savePreview(PreviewRow row) {
        jdbc.update("""
                INSERT INTO simulation_order_preview
                (id, child_id, instrument_id, instrument_name, side, quantity, currency, price, total, expires_at, approval_required)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, row.id(), row.childId(), row.instrumentId(), row.name(), row.side().name(), row.quantity(),
                row.currency().name(), row.price(), row.total(), row.expiresAt().toEpochMilli(), row.approvalRequired());
        if (row.limitPrice() != null) {
            jdbc.update("INSERT INTO simulation_order_price_condition (preview_id, limit_price) VALUES (?, ?)",
                    row.id(), row.limitPrice());
        }
    }

    PreviewRow preview(long childId, String id) {
        return first("""
                SELECT p.*, c.limit_price
                FROM simulation_order_preview p LEFT JOIN simulation_order_price_condition c ON c.preview_id = p.id
                WHERE p.child_id = ? AND p.id = ?
                """,
                (r, n) -> previewRow(r), childId, id).orElseThrow(() -> notFound("모의 주문 검토 내역을 찾을 수 없어요."));
    }

    boolean previewUsed(long childId, String id) {
        return first("SELECT id FROM simulation_order WHERE child_id = ? AND preview_id = ?",
                (r, n) -> r.getString(1), childId, id).isPresent();
    }

    void saveOrder(OrderRow row) {
        jdbc.update("""
                INSERT INTO simulation_order
                (id, child_id, preview_id, parent_id, instrument_id, instrument_name, side, quantity, currency,
                 price, total, status, created_at, filled_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, row.id(), row.childId(), row.previewId(), row.parentId(), row.instrumentId(), row.name(),
                row.side().name(), row.quantity(), row.currency().name(), row.price(), row.total(), row.status().name(),
                row.createdAt().toEpochMilli(), millis(row.filledAt()));
    }

    void resolveOrder(OrderRow row) {
        int updated = jdbc.update("""
                UPDATE simulation_order SET price = ?, total = ?, status = ?, filled_at = ?
                WHERE id = ? AND child_id = ? AND status = 'AWAITING_APPROVAL'
                """, row.price(), row.total(), row.status().name(), millis(row.filledAt()), row.id(), row.childId());
        if (updated != 1) {
            throw conflict("이미 처리된 모의 주문이에요.");
        }
    }

    List<Order> orders(long childId, long viewerId, Instant now) {
        return jdbc.query(ORDERS + """
                WHERE o.child_id = ?
                ORDER BY CASE WHEN o.status = 'AWAITING_APPROVAL' AND o.created_at > ? THEN 0 ELSE 1 END,
                o.created_at DESC, o.id DESC LIMIT 100
                """, (r, n) -> orderRow(r).view(viewerId, now), childId, OrderRow.approvalCutoff(now).toEpochMilli());
    }

    OrderRow order(String id) {
        return first(ORDERS + "WHERE o.id = ?", (r, n) -> orderRow(r), id)
                .orElseThrow(() -> notFound("모의 주문을 찾을 수 없어요."));
    }

    <T> T replay(long childId, long actorId, String op, String key, String fingerprint, Class<T> type) {
        var stored = first("""
                SELECT fingerprint, result_json FROM simulation_idempotency
                WHERE child_id = ? AND actor_id = ? AND operation = ? AND request_key = ?
                """, (r, n) -> new StoredRequest(r.getString(1), r.getString(2)), childId, actorId, op, key);
        if (stored.isEmpty()) {
            return null;
        }
        if (!stored.get().fingerprint().equals(fingerprint)) {
            throw conflict("같은 요청 키에 다른 내용이 들어왔어요.");
        }
        try {
            return json.readValue(stored.get().body(), type);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Could not read an idempotent simulation result", failure);
        }
    }

    void remember(long childId, long actorId, String op, String key, String fingerprint, Object response) {
        try {
            jdbc.update("""
                    INSERT INTO simulation_idempotency
                    (child_id, actor_id, operation, request_key, fingerprint, result_json)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, childId, actorId, op, key, fingerprint, json.writeValueAsString(response));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Could not write an idempotent simulation result", failure);
        }
    }

    private <T> Optional<T> first(String sql, RowMapper<T> mapper, Object... args) {
        return jdbc.query(sql, mapper, args).stream().findFirst();
    }

    private static Long millis(Instant time) {
        return time == null ? null : time.toEpochMilli();
    }

    private static Instant instant(ResultSet r, String field) throws SQLException {
        Long value = r.getObject(field, Long.class);
        return value == null ? null : Instant.ofEpochMilli(value);
    }

    private static PositionRow positionRow(ResultSet r) throws SQLException {
        return new PositionRow(r.getString("instrument_id"), r.getString("instrument_name"),
                Currency.valueOf(r.getString("currency")), r.getLong("quantity"), r.getBigDecimal("average_price"));
    }

    private static FxQuoteRow quoteRow(ResultSet r) throws SQLException {
        return new FxQuoteRow(r.getString("id"), r.getLong("child_id"), Currency.valueOf(r.getString("from_currency")),
                Currency.valueOf(r.getString("to_currency")), r.getBigDecimal("from_amount"), r.getBigDecimal("to_amount"),
                r.getBigDecimal("fx_rate"), r.getDate("rate_date").toLocalDate(), instant(r, "expires_at"));
    }

    private static ExchangeRow exchangeRow(ResultSet r) throws SQLException {
        return new ExchangeRow(r.getString("exchange_id"), quoteRow(r), instant(r, "created_at"));
    }

    private static PreviewRow previewRow(ResultSet r) throws SQLException {
        return new PreviewRow(r.getString("id"), r.getLong("child_id"), r.getString("instrument_id"),
                r.getString("instrument_name"), Side.valueOf(r.getString("side")), r.getLong("quantity"),
                Currency.valueOf(r.getString("currency")), r.getBigDecimal("price"), r.getBigDecimal("total"),
                instant(r, "expires_at"), r.getBoolean("approval_required"), r.getBigDecimal("limit_price"));
    }

    private static OrderRow orderRow(ResultSet r) throws SQLException {
        return new OrderRow(r.getString("id"), r.getLong("child_id"), r.getString("preview_id"),
                r.getObject("parent_id", Long.class), r.getString("instrument_id"), r.getString("instrument_name"),
                Side.valueOf(r.getString("side")), r.getLong("quantity"), Currency.valueOf(r.getString("currency")),
                r.getBigDecimal("price"), r.getBigDecimal("total"), Status.valueOf(r.getString("status")),
                instant(r, "created_at"), instant(r, "filled_at"), r.getBigDecimal("limit_price"));
    }

    static String amount(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private record StoredRequest(String fingerprint, String body) {}

    record PositionRow(String instrumentId, String name, Currency currency, long quantity, BigDecimal averagePrice) {
        Position view() {
            return new Position(instrumentId, name, currency, quantity, amount(averagePrice));
        }
    }

    record FxQuoteRow(String id, long childId, Currency from, Currency to, BigDecimal fromAmount,
                      BigDecimal toAmount, BigDecimal rate, LocalDate rateDate, Instant expiresAt) {
        FxQuote view() {
            return new FxQuote(id, from, to, amount(fromAmount), amount(toAmount), amount(rate),
                    rateDate.toString(), expiresAt.toString());
        }
    }

    record ExchangeRow(String id, FxQuoteRow quote, Instant createdAt) {
        Exchange view() {
            return new Exchange(id, quote.from(), quote.to(), amount(quote.fromAmount()), amount(quote.toAmount()),
                    amount(quote.rate()), createdAt.toString());
        }
    }

    record PreviewRow(String id, long childId, String instrumentId, String name, Side side, long quantity,
                      Currency currency, BigDecimal price, BigDecimal total, Instant expiresAt, boolean approvalRequired,
                      BigDecimal limitPrice) {
        Preview view() {
            return new Preview(id, instrumentId, side, quantity, currency, amount(price), amount(total),
                    expiresAt.toString(), approvalRequired, limitPrice == null ? null : amount(limitPrice));
        }
    }

    record OrderRow(String id, long childId, String previewId, Long parentId, String instrumentId, String name,
                    Side side, long quantity, Currency currency, BigDecimal price, BigDecimal total,
                    Status status, Instant createdAt, Instant filledAt, BigDecimal limitPrice) {
        private static final Duration APPROVAL_TTL = Duration.ofHours(24);

        static Instant approvalCutoff(Instant now) {
            return now.minus(APPROVAL_TTL);
        }

        Status statusAt(Instant now) {
            if (status == Status.AWAITING_APPROVAL && !createdAt.isAfter(approvalCutoff(now))) {
                return Status.EXPIRED;
            }
            return status;
        }

        Order view(long viewer, Instant now) {
            Status currentStatus = statusAt(now);
            return new Order(id, instrumentId, name, side, quantity, currency, amount(price), amount(total), currentStatus,
                    createdAt.toString(), filledAt == null ? null : filledAt.toString(),
                    parentId == null ? null : createdAt.plus(APPROVAL_TTL).toString(),
                    currentStatus == Status.AWAITING_APPROVAL && parentId != null && parentId == viewer,
                    limitPrice == null ? null : amount(limitPrice));
        }

        OrderRow resolved(Status outcome, BigDecimal finalPrice, BigDecimal finalTotal, Instant fillTime) {
            return new OrderRow(id, childId, previewId, parentId, instrumentId, name, side, quantity, currency,
                    finalPrice, finalTotal, outcome, createdAt, fillTime, limitPrice);
        }
    }
}
