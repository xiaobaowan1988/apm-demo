package com.example.apm.tailer;

import io.aeron.driver.MediaDriver;
import io.aeron.driver.ThreadingMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 旁路读取 Aeron Cluster 的 Raft 日志，为引擎生成 span。引擎进程对此没有感知。
 *
 * <p>先上报再保存断点，因此 OAP 或节点故障只会造成延迟；在两步之间崩溃会重复上报最后一批。
 */
public final class TraceTailer {
    private static final Logger LOG = LoggerFactory.getLogger(TraceTailer.class);
    /** 单次读取的上限，追赶大量积压时控制内存占用。 */
    private static final long MAX_CHUNK = 4 * 1024 * 1024;

    private final String service;
    private final boolean fromEarliest;
    private final ClusterLogReader reader;
    private final OapClient oap;
    private final Checkpoint checkpoint;
    private long position;
    private boolean waiting;

    private TraceTailer(String service, boolean fromEarliest, ClusterLogReader reader, OapClient oap,
                        Checkpoint checkpoint) throws IOException {
        this.service = service;
        this.fromEarliest = fromEarliest;
        this.reader = reader;
        this.oap = oap;
        this.checkpoint = checkpoint;
        this.position = checkpoint.load();
    }

    /** @return 是否还有积压 */
    private boolean poll() throws IOException, InterruptedException {
        ClusterLogReader.Source source = reader.source();
        if (source == null) {
            if (!waiting) {
                LOG.warn("majority of nodes unreachable, waiting");
            }
            waiting = true;
            return false;
        }
        waiting = false;
        List<EngineSegment> segments = new ArrayList<>();
        long next;
        long end;
        try {
            long start = source.log().startPosition();
            if (position == Checkpoint.NONE) {
                position = fromEarliest ? start : source.position();
                LOG.info("no checkpoint, starting at position {}", position);
            } else if (position < start) {
                LOG.error("log {}..{} was purged before it was read, spans are lost", position, start);
                position = start;
            }
            end = Math.min(source.position(), position + MAX_CHUNK);
            next = source.log().replay(position, end, (messagePosition, timestampNs, sessionId, buffer, offset,
                length) -> {
                try {
                    EngineSegment segment = EngineSegment.of(service, messagePosition, timestampNs, sessionId,
                        buffer, offset, length);
                    if (segment != null) {
                        segments.add(segment);
                    }
                } catch (RuntimeException e) {
                    LOG.warn("skipping message at position {}", messagePosition, e);
                }
            });
        } catch (RuntimeException e) {
            reader.disconnect(source.host(), e);
            return false;
        }
        if (next > position) {
            oap.send(segments);
            checkpoint.save(next);
            position = next;
            LOG.debug("reported {} segments from {} up to position {}", segments.size(), source.host(), next);
        }
        return end < source.position();
    }

    private static String env(String name, String defaultValue) {
        String value = System.getenv().getOrDefault(name, defaultValue);
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    public static void main(String[] args) throws Exception {
        long intervalMs = Long.parseLong(env("TAILER_INTERVAL_MS", "1000"));
        try (MediaDriver driver = MediaDriver.launchEmbedded(new MediaDriver.Context()
                .threadingMode(ThreadingMode.SHARED).dirDeleteOnShutdown(true));
             ClusterLogReader reader = new ClusterLogReader(driver.aeronDirectoryName(),
                 List.of(env("CLUSTER_HOSTS", null).split(",")))) {
            TraceTailer tailer = new TraceTailer(env("TAILER_SERVICE", null),
                env("TAILER_START", "latest").equals("earliest"), reader,
                new OapClient(env("OAP_ADDRESS", null)),
                new Checkpoint(Path.of(env("TAILER_CHECKPOINT", "checkpoint"))));
            while (true) {
                boolean behind = false;
                try {
                    behind = tailer.poll();
                } catch (IOException e) {
                    LOG.warn("report failed, will retry from position {}: {}", tailer.position, e.toString());
                }
                if (!behind) {
                    Thread.sleep(intervalMs);
                }
            }
        }
    }
}
