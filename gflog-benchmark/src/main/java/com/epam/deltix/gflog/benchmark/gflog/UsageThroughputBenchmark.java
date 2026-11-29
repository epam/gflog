package com.epam.deltix.gflog.benchmark.gflog;

import com.epam.deltix.gflog.api.Log;
import com.epam.deltix.gflog.api.LogFactory;
import net.openhft.affinity.Affinity;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.ThreadParams;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.CommandLineOptions;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

import java.util.concurrent.TimeUnit;

import static com.epam.deltix.gflog.benchmark.util.BenchmarkUtil.*;

/**
 * Throughput of the template API ({@code %s} and {@code .with}) on three trading-path message shapes.
 * Meant for before/after comparison of gflog-core changes: same messages, same config, different core.
 *
 * <p>Logger level is TRACE, so every statement is encoded. A disabled level would only time the level check.
 * {@code usage-noop} measures entry encoding and the copy into the ring buffer.
 * {@code usage-file} also formats the layout used in those deployments
 * ({@code %d{yyyy-MM-dd HH:mm:ss.SSS} %p [%t]: %m%n}).
 * Overflow is WAIT, the library default, so a saturated run still copies every record.
 */
@Warmup(iterations = 3, time = 5)
@Measurement(iterations = 3, time = 15)
@Fork(1)
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Threads(1)
public class UsageThroughputBenchmark {

    private static final int DECIMAL64_EXPONENT_BIAS = 398;
    private static final int DECIMAL64_EXPONENT_SHIFT = 53;

    private static final Log ANVIL = LogFactory.getLog("anvil");
    private static final Log NEURAL_MATCH = LogFactory.getLog("neuralmatch");
    private static final Log MARKET_MAKER = LogFactory.getLog("marketmaker");

    /**
     * Side values are passed as objects, matching an enum or similar value in a {@code .with} argument.
     */
    public enum TradeSide {
        BUY,
        SELL
    }

    @Param({
            "usage-noop",
            "usage-file"
    })
    public String config;

    @Param({"ASCII", "UTF-8"})
    public String encoding;

    @Setup
    public void prepare() {
        GflogBenchmarkUtil.prepare(config, encoding);
    }

    @TearDown
    public void cleanup() {
        GflogBenchmarkUtil.cleanup();
    }

    /**
     * Order-replace acknowledgement. Two order ids and two decimal64 quantities.
     *
     * @param state thread-local order ids and quantities.
     */
    @Benchmark
    public void anvil(final ThreadState state) {
        ANVIL.warn("Order Replace acknowledgement event %s reports order %s as complete. Executed %s out of %s ")
                .with(state.anvilOrderId)
                .with(state.anvilOriginalOrderId)
                .withDecimal64(state.anvilExecutedQuantity)
                .withDecimal64(state.anvilWorkingQuantity);
    }

    /**
     * Three-leg trade. Decimal64 prices and quantities, char-sequence order ids and symbols.
     *
     * @param state thread-local order ids, symbols, prices and leg quantities.
     */
    @Benchmark
    public void neuralMatch(final ThreadState state) {
        NEURAL_MATCH.debug("[%s] traded %s @ %s %s with [%s] %s @ %s %s. Leg quantities: %s,%s,%s")
                .with(state.sellOrderId)
                .withDecimal64(state.tradeQuantity)
                .withDecimal64(state.sellPrice)
                .with(state.sellSymbol)
                .with(state.buyOrderId)
                .withDecimal64(state.tradeQuantity)
                .withDecimal64(state.buyPrice)
                .with(state.buySymbol)
                .withDecimal64(state.legQuantity[0])
                .withDecimal64(state.legQuantity[1])
                .withDecimal64(state.legQuantity[2]);
    }

    /**
     * Fill. Decimal64 price and quantity, alphanumeric exchange id, object side.
     *
     * @param state thread-local bot id, order, price, quantity and exchange.
     */
    @Benchmark
    public void marketMaker(final ThreadState state) {
        MARKET_MAKER.info("BotId: %s - Q_Id: %s Trade: #%s %s %s Prc: %s Qty: %s (%s)")
                .with(state.botId)
                .with(state.quoterIndex)
                .with(state.orderId)
                .with(state.side)
                .with(state.symbol)
                .withDecimal64(state.price)
                .withDecimal64(state.quantity)
                .withAlphanumeric(state.exchangeId);
    }

    /**
     * BID decimal64 for a coefficient that fits in 53 bits.
     * {@code scale} is the number of digits after the decimal point, so {@code (650005, 1)} is 65000.5.
     *
     * @param coefficient significand.
     * @param scale digits after the decimal point.
     * @return the packed decimal64 value.
     */
    static long decimal64(final long coefficient, final int scale) {
        return ((long) (DECIMAL64_EXPONENT_BIAS - scale) << DECIMAL64_EXPONENT_SHIFT) | coefficient;
    }

    /**
     * Deltix alphanumeric packing: 4-bit length in the top bits, then 6-bit characters.
     * At most 10 characters, each in the range 0x20..0x5F.
     *
     * @param text alphanumeric text.
     * @return the packed alphanumeric value.
     */
    static long alphanumeric(final String text) {
        final int length = text.length();
        long value = (long) length << 60;

        for (int i = 0, shift = 54; i < length; i++, shift -= 6) {
            value |= (text.charAt(i) - 0x20L) << shift;
        }

        return value;
    }

    public static void main(final String[] args) throws Exception {
        final CommandLineOptions defaults = new CommandLineOptions(args);
        final Options options = new OptionsBuilder()
                .parent(defaults)
                .include(UsageThroughputBenchmark.class.getName())
                .build();

        new Runner(options).run();
    }

    @State(Scope.Thread)
    public static class ThreadState {

        public CharSequence anvilOrderId = new StringBuilder("C8401-10000042");
        public CharSequence anvilOriginalOrderId = new StringBuilder("C8401-10000001");
        public long anvilExecutedQuantity = decimal64(15, 1);
        public long anvilWorkingQuantity = decimal64(20, 1);

        public CharSequence sellOrderId = new StringBuilder("NM-SELL-10000001");
        public CharSequence buyOrderId = new StringBuilder("NM-BUY-10000002");
        public CharSequence sellSymbol = new StringBuilder("US912810TM55");
        public CharSequence buySymbol = new StringBuilder("US91282CJL54");
        public long sellPrice = decimal64(99123456, 6);
        public long buyPrice = decimal64(99234567, 6);
        public long tradeQuantity = decimal64(5_000_000, 0);
        public long[] legQuantity = {
                decimal64(5_000_000, 0),
                decimal64(10_000_000, 0),
                decimal64(5_000_000, 0)
        };

        public long botId = 1042L;
        public CharSequence quoterIndex = new StringBuilder("1042_1");
        public CharSequence orderId = new StringBuilder("C8401-10000042");
        public TradeSide side = TradeSide.BUY;
        public CharSequence symbol = new StringBuilder("BTC-USDT");
        public long price = decimal64(650005, 1);
        public long quantity = decimal64(125, 3);
        public long exchangeId = alphanumeric("BINANCE");

        @Setup
        public void setup(final ThreadParams params) {
            Thread.currentThread().setName(THREAD);

            if (AFFINITY_BASE >= 0 && AFFINITY_STEP >= 0) {
                final int index = params.getThreadIndex();
                final int affinity = AFFINITY_BASE + index * AFFINITY_STEP;

                Affinity.setAffinity(affinity);
            }
        }

    }

}
