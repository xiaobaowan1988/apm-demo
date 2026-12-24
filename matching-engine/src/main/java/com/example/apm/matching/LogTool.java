package com.example.apm.matching;

import com.example.apm.common.Protocol;
import com.example.apm.common.Protocol.NewOrder;
import com.example.apm.common.ProtocolDecoder;
import com.example.apm.common.Side;
import com.example.apm.common.Symbols;
import io.aeron.Aeron;
import io.aeron.FragmentAssembler;
import io.aeron.Subscription;
import io.aeron.archive.client.AeronArchive;
import io.aeron.cluster.ConsensusModule;
import io.aeron.cluster.client.AeronCluster;
import io.aeron.cluster.codecs.MessageHeaderDecoder;
import io.aeron.cluster.codecs.SessionMessageHeaderDecoder;
import io.aeron.driver.MediaDriver;
import io.aeron.driver.ThreadingMode;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.concurrent.BackoffIdleStrategy;
import org.agrona.concurrent.IdleStrategy;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;

/**
 * 从某个节点的 Archive 读取 Raft 日志，查出历史输入，并在本地重放得到当时的回报和订单簿。
 *
 * <p>只向目标节点的 Archive 请求回放，不连接集群，因此不会产生会话，也不经过撮合线程。
 * 它与引擎打包在同一个 jar 里：重放结果只有在代码版本与当时一致时才可信。
 */
public final class LogTool {
    private static final String USAGE = """
        usage: <node-host> [--order-id N | --trace-id ID | --position P] [--book]
          不带条件时输出全部输入；--book 额外输出每条匹配的输入执行后的订单簿""";
    private static final int ARCHIVE_PORT = 9001;
    private static final int REPLAY_STREAM_ID = 1000;
    private static final long STALL_TIMEOUT_NS = 10_000_000_000L;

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
                && (traceId == null || traceId.equals(traceId(ProtocolDecoder.sw8(buffer, offset, length))));
        }
    }

    private final Query query;
    private final MatchingEngine engine = new MatchingEngine(null);
    private final ExpandableArrayBuffer reply = new ExpandableArrayBuffer(4096);
    private final MessageHeaderDecoder messageHeader = new MessageHeaderDecoder();
    private final SessionMessageHeaderDecoder sessionHeader = new SessionMessageHeaderDecoder();
    private int scanned;
    private int matched;

    private LogTool(Query query) {
        this.query = query;
    }

    private static String traceId(String sw8) {
        String[] parts = sw8.split("-");
        return parts.length < 2 ? "" : new String(Base64.getDecoder().decode(parts[1]), StandardCharsets.UTF_8);
    }

    private void run() throws Exception {
        String localHost = InetAddress.getLocalHost().getHostAddress();
        try (MediaDriver driver = MediaDriver.launchEmbedded(new MediaDriver.Context()
                .threadingMode(ThreadingMode.SHARED).dirDeleteOnShutdown(true));
             AeronArchive archive = AeronArchive.connect(new AeronArchive.Context()
                 .aeronDirectoryName(driver.aeronDirectoryName())
                 .controlRequestChannel("aeron:udp?endpoint=" + query.host + ":" + ARCHIVE_PORT)
                 .controlResponseChannel("aeron:udp?endpoint=" + localHost + ":0"))) {
            long recordingId = findLogRecording(archive);
            long start = archive.getStartPosition(recordingId);
            if (start != 0) {
                throw new IllegalStateException("log before position " + start
                    + " has been purged, replaying from a snapshot is not supported");
            }
            long end = archive.getMaxRecordedPosition(recordingId);
            if (end > start) {
                replay(archive, recordingId, start, end, "aeron:udp?endpoint=" + localHost + ":0");
            }
            System.out.printf("scanned %d inputs up to position %d, %d matched%n", scanned, end, matched);
        }
    }

    /** 可能存在多份日志录制（例如节点重新复制过日志），取最新的一份。 */
    private static long findLogRecording(AeronArchive archive) {
        long[] best = {-1, -1};
        archive.listRecordings(0, Integer.MAX_VALUE, (controlSessionId, correlationId, recordingId, startTimestamp,
            stopTimestamp, startPosition, stopPosition, initialTermId, segmentFileLength, termBufferLength, mtuLength,
            sessionId, streamId, strippedChannel, originalChannel, sourceIdentity) -> {
            if (streamId == ConsensusModule.Configuration.LOG_STREAM_ID_DEFAULT) {
                best[0] = Math.max(best[0], recordingId);
            }
        });
        if (best[0] < 0) {
            throw new IllegalStateException("no cluster log recording found");
        }
        return best[0];
    }

    private void replay(AeronArchive archive, long recordingId, long start, long end, String channel) {
        IdleStrategy idle = new BackoffIdleStrategy();
        FragmentAssembler assembler = new FragmentAssembler((buffer, offset, length, header) ->
            onLogMessage(header.position(), buffer, offset, length));
        Aeron aeron = archive.context().aeron();
        try (Subscription subscription = aeron.addSubscription(channel, REPLAY_STREAM_ID)) {
            // 端口由系统分配，回放请求里必须带上实际端口
            String resolved;
            long deadlineNs = System.nanoTime() + STALL_TIMEOUT_NS;
            while ((resolved = subscription.tryResolveChannelEndpointPort()) == null) {
                if (System.nanoTime() - deadlineNs > 0) {
                    throw new IllegalStateException("failed to bind replay endpoint " + channel);
                }
                idle.idle();
            }
            archive.startReplay(recordingId, start, end - start, resolved, REPLAY_STREAM_ID);

            long position = start;
            long lastProgressNs = System.nanoTime();
            while (position < end) {
                int fragments = subscription.poll(assembler, 64);
                if (fragments > 0) {
                    position = subscription.imageAtIndex(0).position();
                    lastProgressNs = System.nanoTime();
                } else if (System.nanoTime() - lastProgressNs > STALL_TIMEOUT_NS) {
                    throw new IllegalStateException("replay stalled at position " + position + " of " + end);
                }
                idle.idle(fragments);
            }
        }
    }

    /** 日志里还有会话开关、任期、定时器等事件，只有会话消息会交给状态机。 */
    private void onLogMessage(long position, DirectBuffer buffer, int offset, int length) {
        messageHeader.wrap(buffer, offset);
        if (messageHeader.schemaId() != MessageHeaderDecoder.SCHEMA_ID
            || messageHeader.templateId() != SessionMessageHeaderDecoder.TEMPLATE_ID) {
            return;
        }
        sessionHeader.wrap(buffer, offset + MessageHeaderDecoder.ENCODED_LENGTH,
            messageHeader.blockLength(), messageHeader.version());
        int bodyOffset = offset + AeronCluster.SESSION_HEADER_LENGTH;
        int bodyLength = length - AeronCluster.SESSION_HEADER_LENGTH;
        scanned++;

        boolean isOrder = Protocol.type(buffer, bodyOffset) == Protocol.NEW_ORDER;
        int replyLength = isOrder ? engine.process(buffer, bodyOffset, reply) : 0;
        if (!query.matches(position, buffer, bodyOffset, bodyLength)) {
            return;
        }
        matched++;
        // 集群使用纳秒时钟，见 ClusterNode
        Instant time = Instant.ofEpochSecond(0, sessionHeader.timestamp());
        System.out.printf("position=%d time=%s session=%d trace=%s%n  in  %s%n", position, time,
            sessionHeader.clusterSessionId(), traceId(ProtocolDecoder.sw8(buffer, bodyOffset, bodyLength)),
            ProtocolDecoder.describe(buffer, bodyOffset, bodyLength));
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

    public static void main(String[] args) throws Exception {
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
