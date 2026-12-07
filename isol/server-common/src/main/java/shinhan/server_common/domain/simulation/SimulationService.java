package shinhan.server_common.domain.simulation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import shinhan.server_common.domain.simulation.SimulationLedger.ExchangeRow;
import shinhan.server_common.domain.simulation.SimulationLedger.FxQuoteRow;
import shinhan.server_common.domain.simulation.SimulationLedger.OrderRow;
import shinhan.server_common.domain.simulation.SimulationLedger.PositionRow;
import shinhan.server_common.domain.simulation.SimulationLedger.PreviewRow;
import shinhan.server_common.domain.simulation.market.MeritzMarketData;
import shinhan.server_common.domain.simulation.market.MarketData;
import shinhan.server_common.notification.service.RequestNotice;
import shinhan.server_common.notification.service.RequestNotificationWriter;

import static shinhan.server_common.domain.simulation.SimulationModels.*;

@Service
class SimulationService {
    private static final Duration DRAFT_TTL = Duration.ofSeconds(60);
    private static final Duration BOOK_TTL = Duration.ofSeconds(15);
    private static final Pattern BOOK_PRICE = Pattern.compile("[0-9]{1,14}(\\.[0-9]{1,10})?");
    private static final String EXCHANGE_OP = "EXCHANGE";
    private static final String ORDER_OP = "ORDER";
    private static final String DECISION_OP = "DECISION";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final SimulationLedger ledger;
    private final SimulationAccess access;
    private final MarketData market;
    private final RequestNotificationWriter notifications;
    private final Clock clock;

    @Autowired
    SimulationService(SimulationLedger ledger, SimulationAccess access, MarketData market,
                      RequestNotificationWriter notifications) {
        this(ledger, access, market, notifications, Clock.systemUTC());
    }

    SimulationService(SimulationLedger ledger, SimulationAccess access, MarketData market,
                      RequestNotificationWriter notifications, Clock clock) {
        this.ledger = ledger;
        this.access = access;
        this.market = market;
        this.notifications = notifications;
        this.clock = clock;
    }

    Account account(long actor, Long requestedChild) {
        long child = requestedChild == null ? actor : requestedChild;
        access.requireViewer(actor, child);
        return ledger.locked(child, clock.instant(), () -> new Account(child, ledger.balances(child),
                ledger.positions(child), ledger.orders(child, actor, clock.instant()), ledger.exchanges(child)));
    }

    FxQuote quoteExchange(long child, Currency from, Currency to, String rawAmount) {
        access.requireChild(child);
        if (from == null || to == null || from == to) {
            throw invalid("원화와 달러 중 서로 다른 통화를 골라주세요.");
        }
        BigDecimal debit = inputAmount(rawAmount, from);
        MeritzMarketData.FxRate source = fxRate();
        BigDecimal credit = from == Currency.KRW
                ? debit.divide(source.krwPerUsd(), to.scale(), RoundingMode.DOWN)
                : debit.multiply(source.krwPerUsd()).setScale(to.scale(), RoundingMode.DOWN);
        if (credit.signum() <= 0 || credit.precision() > 20) {
            throw invalid("환전 가능한 금액을 입력해주세요.");
        }
        return ledger.locked(child, clock.instant(), () -> {
            requireCash(child, from, debit);
            FxQuoteRow result = new FxQuoteRow(id(), child, from, to, debit, credit,
                    source.krwPerUsd(), source.rateDate(), clock.instant().plus(DRAFT_TTL));
            ledger.saveQuote(result);
            return result.view();
        });
    }

    Exchange exchange(long child, String quoteId, String key) {
        access.requireChild(child);
        String quote = identifier(quoteId);
        String request = requestKey(key);
        return ledger.locked(child, clock.instant(), () -> {
            Exchange replay = ledger.replay(child, child, EXCHANGE_OP, request, quote, Exchange.class);
            if (replay != null) {
                return replay;
            }
            FxQuoteRow row = ledger.quote(child, quote);
            if (ledger.quoteUsed(child, quote)) {
                throw conflict("이미 사용한 환전 견적이에요.");
            }
            requireUnexpired(row.expiresAt());
            Instant now = clock.instant();
            String exchangeId = id();
            ledger.adjustCash(child, row.from(), row.fromAmount().negate(), EXCHANGE_OP, exchangeId, now);
            ledger.adjustCash(child, row.to(), row.toAmount(), EXCHANGE_OP, exchangeId, now);
            ledger.saveExchange(exchangeId, row, now);
            Exchange result = new ExchangeRow(exchangeId, row, now).view();
            ledger.remember(child, child, EXCHANGE_OP, request, quote, result);
            return result;
        });
    }

    Exchange exchangeDetail(long actor, String exchangeId) {
        ExchangeRow exchange = ledger.exchange(identifier(exchangeId));
        access.requireViewer(actor, exchange.quote().childId());
        return exchange.view();
    }

    Preview previewOrder(long child, String instrumentId, Side side, Long quantity) {
        return previewOrder(child, instrumentId, side, quantity, null);
    }

    Preview previewOrder(long child, String instrumentId, Side side, Long quantity, String rawLimitPrice) {
        access.requireChild(child);
        if (instrumentId == null || instrumentId.isBlank() || instrumentId.length() > 64
                || side == null || quantity == null || quantity < 1 || quantity > 1_000_000) {
            throw invalid("종목, 매수·매도 방향, 1주 이상의 수량을 확인해주세요.");
        }
        var instrument = market.instrument(instrumentId);
        Currency currency = Currency.valueOf(instrument.currency());
        BigDecimal limitPrice = inputLimitPrice(rawLimitPrice, currency);
        var execution = execution(instrument.id(), side, quantity, currency, limitPrice);
        checkPurchaseLimit(child, side, currency, execution.total());
        return ledger.locked(child, clock.instant(), () -> {
            requireFreshBook(execution.receivedAt());
            checkResources(child, instrument.id(), side, quantity, currency, execution.total());
            boolean approval = requiresApproval(child, instrument.id(), side);
            PreviewRow preview = new PreviewRow(id(), child, instrument.id(), instrument.name(), side, quantity,
                    currency, execution.price(), execution.total(), clock.instant().plus(DRAFT_TTL), approval, limitPrice);
            ledger.savePreview(preview);
            return preview.view();
        });
    }

    Order createOrder(long child, String previewId, Long parentId, String key) {
        access.requireChild(child);
        String preview = identifier(previewId);
        String request = requestKey(key);
        String fingerprint = preview + ":" + (parentId == null ? "-" : parentId);
        var prepared = ledger.locked(child, clock.instant(), () -> {
            Order replay = ledger.replay(child, child, ORDER_OP, request, fingerprint, Order.class);
            if (replay != null) {
                return new Preparation<>(replay, (PreviewRow) null);
            }
            return new Preparation<>((Order) null, pendingPreview(child, preview));
        });
        if (prepared.replay() != null) {
            return prepared.replay();
        }
        PreviewRow initial = prepared.draft();
        if (initial.approvalRequired() && parentId == null) {
            throw invalid("이 종목의 첫 매수를 확인해 줄 보호자를 선택해주세요.");
        }
        Execution execution = initial.approvalRequired()
                ? null
                : execution(initial.instrumentId(), initial.side(), initial.quantity(), initial.currency(), initial.limitPrice());
        BigDecimal total = execution == null ? initial.total() : execution.total();
        checkPurchaseLimit(child, initial.side(), initial.currency(), total);
        return ledger.locked(child, clock.instant(), () -> {
            Order replay = ledger.replay(child, child, ORDER_OP, request, fingerprint, Order.class);
            if (replay != null) {
                return replay;
            }
            PreviewRow row = pendingPreview(child, preview);
            if (row.approvalRequired()) {
                access.requireLinkedParent(parentId, child);
            } else {
                if (requiresApproval(child, row.instrumentId(), row.side())) {
                    throw conflict("보유 내역이 바뀌었어요. 주문을 다시 검토해주세요.");
                }
                requireReviewedPrice(execution, row.side(), row.price(), row.total(), row.limitPrice());
            }
            checkResources(child, row.instrumentId(), row.side(), row.quantity(), row.currency(), total);
            Instant now = clock.instant();
            OrderRow order = new OrderRow(id(), child, row.id(), row.approvalRequired() ? parentId : null,
                    row.instrumentId(), row.name(), row.side(), row.quantity(), row.currency(),
                    execution == null ? row.price() : execution.price(), total,
                    row.approvalRequired() ? Status.AWAITING_APPROVAL : Status.FILLED, now,
                    row.approvalRequired() ? null : now, row.limitPrice());
            if (!row.approvalRequired()) {
                settle(order, now);
            }
            ledger.saveOrder(order);
            Order result = order.view(child, now);
            ledger.remember(child, child, ORDER_OP, request, fingerprint, result);
            if (row.approvalRequired()) {
                notifications.afterCommit(new RequestNotice(RequestNotice.Type.INVESTMENT_ORDER, order.id(), child,
                        parentId, RequestNotice.seoulTime(now)));
            }
            return result;
        });
    }

    Order orderDetail(long actor, String orderId) {
        OrderRow order = ledger.order(identifier(orderId));
        access.requireViewer(actor, order.childId());
        return order.view(actor, clock.instant());
    }

    Order decide(long actor, String orderId, Decision decision, String key) {
        if (decision == null) {
            throw invalid("승인 또는 거절을 선택해주세요.");
        }
        String order = identifier(orderId);
        String request = requestKey(key);
        String fingerprint = order + ":" + decision;
        OrderRow initial = ledger.order(order);
        requireReviewer(actor, initial);
        long child = initial.childId();
        Order prior = ledger.locked(child, clock.instant(), () -> {
            Order replay = ledger.replay(child, actor, DECISION_OP, request, fingerprint, Order.class);
            if (replay == null) {
                requirePending(ledger.order(order));
            }
            return replay;
        });
        if (prior != null) {
            return prior;
        }
        Execution execution = decision == Decision.APPROVE
                ? execution(initial.instrumentId(), initial.side(), initial.quantity(), initial.currency(), initial.limitPrice())
                : null;
        if (execution != null) {
            checkPurchaseLimit(child, initial.side(), initial.currency(), execution.total());
        }
        return ledger.locked(child, clock.instant(), () -> {
            OrderRow row = ledger.order(order);
            requireReviewer(actor, row);
            Order replay = ledger.replay(child, actor, DECISION_OP, request, fingerprint, Order.class);
            if (replay != null) {
                return replay;
            }
            requirePending(row);
            Instant now = clock.instant();
            OrderRow resolved;
            if (decision == Decision.REJECT) {
                resolved = row.resolved(Status.REJECTED, row.price(), row.total(), null);
            } else {
                requireReviewedPrice(execution, row.side(), row.price(), row.total(), row.limitPrice());
                checkResources(child, row.instrumentId(), row.side(), row.quantity(), row.currency(), execution.total());
                resolved = row.resolved(Status.FILLED, execution.price(), execution.total(), now);
                settle(resolved, now);
            }
            ledger.resolveOrder(resolved);
            Order result = resolved.view(actor, now);
            ledger.remember(child, actor, DECISION_OP, request, fingerprint, result);
            return result;
        });
    }

    private PreviewRow pendingPreview(long child, String previewId) {
        PreviewRow row = ledger.preview(child, previewId);
        if (ledger.previewUsed(child, previewId)) {
            throw conflict("이미 사용한 모의 주문 검토 내역이에요.");
        }
        requireUnexpired(row.expiresAt());
        return row;
    }

    private void requireReviewer(long actor, OrderRow row) {
        if (row.parentId() == null || row.parentId() != actor) {
            throw forbidden();
        }
        access.requireLinkedParent(actor, row.childId());
    }

    private void requirePending(OrderRow row) {
        Status status = row.statusAt(clock.instant());
        if (status == Status.EXPIRED) {
            throw conflict("보호자 승인 시간이 지났어요. 새 모의 주문을 요청해주세요.");
        }
        if (status != Status.AWAITING_APPROVAL) {
            throw conflict("이미 처리된 모의 주문이에요.");
        }
    }

    private void requireUnexpired(Instant expiresAt) {
        if (!clock.instant().isBefore(expiresAt)) {
            throw conflict("확인 시간이 지났어요. 새 견적이나 주문 검토를 열어주세요.");
        }
    }

    private Execution execution(String instrumentId, Side side, long quantity, Currency currency, BigDecimal limitPrice) {
        market.requireRegularSession(instrumentId);
        var book = market.orderBook(instrumentId);
        requireFreshBook(book.receivedAt());
        if (book.delayed() || !instrumentId.equals(book.instrumentId())
                || !currency.name().equals(book.currency()) || book.asks().isEmpty() || book.bids().isEmpty()) {
            throw conflict("확인된 매수·매도 호가를 받은 뒤 다시 시도해주세요.");
        }
        var ask = book.asks().get(0);
        var bid = book.bids().get(0);
        BigDecimal askPrice = sourceNumber(ask.price());
        BigDecimal bidPrice = sourceNumber(bid.price());
        if (askPrice.compareTo(bidPrice) <= 0) {
            throw conflict("정상 호가 범위를 확인할 수 없어요. 잠시 후 다시 시도해주세요.");
        }
        List<MeritzMarketData.Level> levels = side == Side.BUY ? book.asks() : book.bids();
        BigDecimal notional;
        if (limitPrice == null) {
            Long available = levels.get(0).quantity();
            if (available == null || available < quantity) {
                throw conflict("확인 가능한 호가 잔량보다 수량이 많아요.");
            }
            BigDecimal price = side == Side.BUY ? askPrice : bidPrice;
            notional = price.multiply(BigDecimal.valueOf(quantity));
        } else {
            notional = matchPriceCondition(levels, side, quantity, limitPrice);
        }
        BigDecimal price = notional.divide(BigDecimal.valueOf(quantity), 10, RoundingMode.HALF_UP);
        BigDecimal total = notional.setScale(currency.scale(), RoundingMode.HALF_UP);
        if (total.signum() <= 0 || total.precision() > 20) {
            throw conflict("지원하는 모의 주문 금액 범위를 벗어났어요.");
        }
        return new Execution(price, total, book.receivedAt());
    }

    private static BigDecimal matchPriceCondition(List<MeritzMarketData.Level> levels, Side side, long quantity,
                                                  BigDecimal limitPrice) {
        BigDecimal notional = BigDecimal.ZERO;
        BigDecimal previous = null;
        long remaining = quantity;
        for (var level : levels) {
            BigDecimal price = sourceNumber(level.price());
            if (worsePrice(side, price, limitPrice)) {
                break;
            }
            if (previous != null && !worsePrice(side, price, previous)) {
                throw conflict("정상 호가 범위를 확인할 수 없어요. 잠시 후 다시 시도해주세요.");
            }
            previous = price;
            if (level.quantity() != null && level.quantity() > 0) {
                long filled = Math.min(remaining, level.quantity());
                notional = notional.add(price.multiply(BigDecimal.valueOf(filled)));
                remaining -= filled;
                if (remaining == 0) {
                    return notional;
                }
            }
        }
        throw conflict("선택한 가격 범위의 호가 잔량이 부족해요. 가격이나 수량을 다시 확인해주세요.");
    }

    private void requireReviewedPrice(Execution execution, Side side, BigDecimal reviewedPrice,
                                      BigDecimal reviewedTotal, BigDecimal limitPrice) {
        requireFreshBook(execution.receivedAt());
        boolean moved = limitPrice == null
                ? worsePrice(side, execution.price(), reviewedPrice)
                : worsePrice(side, execution.total(), reviewedTotal);
        if (moved) {
            throw conflict("호가가 확인한 주문 조건을 벗어났어요. 가격과 수량을 다시 확인해주세요.");
        }
    }

    private static boolean worsePrice(Side side, BigDecimal current, BigDecimal bound) {
        int compared = current.compareTo(bound);
        return side == Side.BUY ? compared > 0 : compared < 0;
    }

    private void requireFreshBook(Instant receivedAt) {
        Instant now = clock.instant();
        if (receivedAt == null || receivedAt.isBefore(now.minus(BOOK_TTL)) || receivedAt.isAfter(now.plusSeconds(1))) {
            throw conflict("최신 호가를 다시 받은 뒤 주문해주세요.");
        }
    }

    private boolean requiresApproval(long child, String instrumentId, Side side) {
        return side == Side.BUY
                && ledger.position(child, instrumentId).isEmpty();
    }

    private void checkResources(long child, String instrumentId, Side side, long quantity,
                                Currency currency, BigDecimal total) {
        if (side == Side.BUY) {
            requireCash(child, currency, total);
        } else if (ledger.position(child, instrumentId).map(PositionRow::quantity).orElse(0L) < quantity) {
            throw conflict("모의계좌에서 보유한 수량보다 많이 팔 수 없어요.");
        }
    }

    private void requireCash(long child, Currency currency, BigDecimal total) {
        if (ledger.available(child, currency).compareTo(total) < 0) {
            throw conflict(currency == Currency.USD ? "가상 달러가 부족해요. 모의 환전을 먼저 진행해주세요."
                    : "가상 원화가 부족해요.");
        }
    }

    private void checkPurchaseLimit(long child, Side side, Currency currency, BigDecimal total) {
        if (side == Side.BUY) {
            BigDecimal won = currency == Currency.KRW ? total : total.multiply(fxRate().krwPerUsd());
            access.checkPurchaseLimit(child, won);
        }
    }

    private MeritzMarketData.FxRate fxRate() {
        var rate = market.usdRate();
        Instant now = clock.instant();
        LocalDate localDate = now.atZone(SEOUL).toLocalDate();
        if (rate.rateDate() == null || rate.rateDate().isAfter(localDate)
                || rate.rateDate().isBefore(localDate.minusDays(7))
                || rate.krwPerUsd() == null || rate.krwPerUsd().signum() <= 0
                || rate.krwPerUsd().compareTo(new BigDecimal("100000")) > 0
                || rate.krwPerUsd().scale() > 10) {
            throw conflict("최근 모의 환전 기준환율을 확인한 뒤 다시 시도해주세요.");
        }
        return rate;
    }

    private void settle(OrderRow order, Instant time) {
        PositionRow current = ledger.position(order.childId(), order.instrumentId())
                .orElse(new PositionRow(order.instrumentId(), order.name(), order.currency(), 0, BigDecimal.ZERO));
        boolean buy = order.side() == Side.BUY;
        long remaining = Math.addExact(current.quantity(), buy ? order.quantity() : -order.quantity());
        BigDecimal average = current.averagePrice();
        if (buy) {
            BigDecimal existingCost = average.multiply(BigDecimal.valueOf(current.quantity()));
            average = existingCost.add(order.total()).divide(BigDecimal.valueOf(remaining), 10, RoundingMode.HALF_UP);
        }
        ledger.adjustCash(order.childId(), order.currency(), buy ? order.total().negate() : order.total(),
                "FILL", order.id(), time);
        ledger.setPosition(order.childId(), new PositionRow(order.instrumentId(), order.name(), order.currency(),
                remaining, remaining == 0 ? BigDecimal.ZERO : average));
    }

    private static BigDecimal inputAmount(String value, Currency currency) {
        if (value == null || !value.matches("[0-9]{1,13}(\\.[0-9]{1,2})?")) {
            throw invalid("환전할 금액을 숫자로 입력해주세요.");
        }
        BigDecimal amount = new BigDecimal(value).stripTrailingZeros();
        if (amount.signum() <= 0 || amount.scale() > currency.scale()) {
            throw invalid("환전할 통화의 금액과 최소 단위를 확인해주세요.");
        }
        return amount;
    }

    private static BigDecimal sourceNumber(String value) {
        if (value == null || !BOOK_PRICE.matcher(value).matches()) {
            throw conflict("모의 체결에 사용할 호가를 확인할 수 없어요.");
        }
        BigDecimal parsed = new BigDecimal(value);
        if (parsed.signum() <= 0) {
            throw conflict("모의 체결에 사용할 호가를 확인할 수 없어요.");
        }
        return parsed;
    }

    private static BigDecimal inputLimitPrice(String value, Currency currency) {
        if (value == null) {
            return null;
        }
        if (!BOOK_PRICE.matcher(value).matches()) {
            throw invalid("선택한 호가의 가격을 다시 확인해주세요.");
        }
        BigDecimal price = new BigDecimal(value).stripTrailingZeros();
        if (price.signum() <= 0 || (currency == Currency.KRW && price.scale() > 0)) {
            throw invalid("선택한 호가의 가격을 다시 확인해주세요.");
        }
        return price;
    }

    private static String identifier(String input) {
        if (input == null || !input.matches("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
            throw invalid("모의투자 내역 식별자를 확인해주세요.");
        }
        return UUID.fromString(input).toString();
    }

    private static String requestKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw invalid("올바른 Idempotency-Key가 필요해요.");
        }
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private record Preparation<T>(Order replay, T draft) {}
    private record Execution(BigDecimal price, BigDecimal total, Instant receivedAt) {}
}
