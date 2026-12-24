package com.example.apm.matching;

import com.example.apm.common.ClusterLog;
import com.example.apm.common.Protocol;
import com.example.apm.common.Protocol.NewOrder;
import com.example.apm.common.ProtocolDecoder;
import com.example.apm.common.Side;
import com.example.apm.common.Symbols;
import com.example.apm.common.TraceTrailer;
import io.aeron.driver.MediaDriver;
import io.aeron.driver.ThreadingMode;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;

/**
 * 从某个节点的 Archive 读取 Raft 日志，查出历史输入，并在本地重放得到当时的回报和订单簿。
 *
 * <p>它与引擎打包在同一个 jar 里：重放结果只有在代码版本与当时一致时才可信。
 */
public final class LogTool {
    private static final String USAGE = """
        usage: <node-host> [--order-id N | --trace-id ID | --position P] [--book]
          不带条件时输出全部输入；--book 额外输出每条匹配的输入执行后的订单簿""";

    private record Query(String host, Map<String, String> options, boolean book) {
        static Query parse(String[] args) {
            if (args.length == 0 || args[0].startsWith("--")) {
                throw new IllegalArgumentException(USAGE);
            }
            Map<String, String> options = new TreeMap<>();
            boolean book = false;
            for (int i = 1; i < args.length; i++) {
                switch (args[i]) {
                    case "--book" -> book = true;
                    case "--order-id", "--trace-id", "--position" -> {
                        if (i + 1 == args.length) {
                            throw new IllegalArgumentException(USAGE);
                        }
                        options.put(args[i], args[++i]);
                    }
                    default -> throw new IllegalArgumentException(USAGE);
                }
            }
            return new Query(args[0], options, book);
        }

        boolean matches(long position, DirectBuffer buffer, int offset, int length) {
            String orderId = options.get("--order-id");
            String traceId = options.get("--trace-id");
            String wanted = options.get("--position");
            return (wanted == null || Long.parseLong(wanted) == position)
                && (orderId == null || Protocol.type(buffer, offset) == Protocol.NEW_ORDER
                    && buffer.getLong(offset + NewOrder.ORDER_ID) == Long.parseLong(orderId))
                && (traceId == null || traceId.equals(traceId(TraceTrailer.read(buffer, offset, length))));
        }
    }

    private final Query query;
    private final MatchingEngine engine = new MatchingEngine();
    private final ExpandableArrayBuffer reply = new ExpandableArrayBuffer(4096);
    private int scanned;
    private int matched;

    private LogTool(Query query) {
        this.query = query;
    }

    private static String traceId(String sw8) {
        String[] parts = sw8.split("-");
        return parts.length < 2 ? "" : new String(Base64.getDecoder().decode(parts[1]), StandardCharsets.UTF_8);
    }

    private void run() {
        try (MediaDriver driver = MediaDriver.launchEmbedded(new MediaDriver.Context()
                .threadingMode(ThreadingMode.SHARED).dirDeleteOnShutdown(true));
             ClusterLog log = new ClusterLog(driver.aeronDirectoryName(), query.host)) {
            long start = log.startPosition();
            if (start != 0) {
                throw new IllegalStateException("log before position " + start
                    + " has been purged, replaying from a snapshot is not supported");
            }
            long end = log.recordedPosition();
            log.replay(start, end, this::onMessage);
            System.out.printf("scanned %d inputs up to position %d, %d matched%n", scanned, end, matched);
        }
    }

    private void onMessage(long position, long timestampNs, long sessionId, DirectBuffer buffer, int offset,
                           int length) {
        scanned++;
        boolean isOrder = Protocol.type(buffer, offset) == Protocol.NEW_ORDER;
        int replyLength = isOrder ? engine.process(buffer, offset, reply) : 0;
        if (!query.matches(position, buffer, offset, length)) {
            return;
        }
        matched++;
        System.out.printf("position=%d time=%s session=%d trace=%s%n  in  %s%n", position,
            Instant.ofEpochSecond(0, timestampNs), sessionId, traceId(TraceTrailer.read(buffer, offset, length)),
            ProtocolDecoder.describe(buffer, offset, length));
        if (isOrder) {
            System.out.printf("  out %s%n", ProtocolDecoder.describe(reply, 0, replyLength));
            if (query.book) {
                printBooks();
            }
        }
    }

    private void printBooks() {
        engine.books().forEach((symbolId, book) -> {
            StringJoiner orders = new StringJoiner(", ", "[", "]");
            book.forEach((orderId, side, price, qty) ->
                orders.add((side == Side.BUY ? "BUY " : "SELL ") + qty + "@" + price + " #" + orderId));
            System.out.printf("  book %s %s%n", Symbols.nameOf(symbolId), orders);
        });
    }

    public static void main(String[] args) {
        Query query;
        try {
            query = Query.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(2);
            return;
        }
        new LogTool(query).run();
    }
}
