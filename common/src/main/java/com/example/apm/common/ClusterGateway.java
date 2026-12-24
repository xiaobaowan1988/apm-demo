package com.example.apm.common;

import io.aeron.Publication;
import io.aeron.cluster.client.AeronCluster;
import io.aeron.cluster.client.EgressListener;
import io.aeron.driver.MediaDriver;
import io.aeron.driver.ThreadingMode;
import io.aeron.logbuffer.Header;
import org.agrona.CloseHelper;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.BackoffIdleStrategy;
import org.agrona.concurrent.IdleStrategy;
import org.agrona.concurrent.UnsafeBuffer;
import org.apache.skywalking.apm.toolkit.trace.ActiveSpan;
import org.apache.skywalking.apm.toolkit.trace.ContextCarrierRef;
import org.apache.skywalking.apm.toolkit.trace.Tracer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 业务线程到 Aeron Cluster 的同步请求/响应网关。
 *
 * <p>AeronCluster 客户端不是线程安全的，因此由单个线程独占，业务线程只负责入队并等待结果。
 * Exit span 在业务线程上创建和结束，其耗时就是真实的“入队 + 共识 + 处理 + 回报”往返时间。
 */
public final class ClusterGateway implements AutoCloseable, EgressListener {
    private static final Logger LOG = LoggerFactory.getLogger(ClusterGateway.class);
    private static final long KEEP_ALIVE_INTERVAL_NS = TimeUnit.SECONDS.toNanos(1);
    private static final long RECONNECT_DELAY_MS = 1_000;

    @FunctionalInterface
    public interface Encoder {
        int encode(MutableDirectBuffer buffer, long correlationId, String sw8);
    }

    private record Request(long correlationId, DirectBuffer message, int length, long deadlineNs) {
    }

    private final String peer;
    private final String ingressEndpoints;
    private final String egressChannel;
    private final long timeoutMs;
    private final MediaDriver mediaDriver;
    private final Thread thread;
    private final AtomicLong nextCorrelationId = new AtomicLong();
    private final Queue<Request> queue = new ConcurrentLinkedQueue<>();
    private final Map<Long, CompletableFuture<DirectBuffer>> pending = new ConcurrentHashMap<>();
    private volatile boolean running = true;

    /**
     * @param hosts      集群成员主机名，逗号分隔，顺序即 memberId
     * @param egressHost 本机可被集群访问到的主机名
     */
    public ClusterGateway(String hosts, String egressHost, long timeoutMs) {
        this.ingressEndpoints = ClusterNode.ingressEndpoints(hosts);
        this.peer = ClusterNode.peer(hosts);
        this.egressChannel = "aeron:udp?term-length=1m|endpoint=" + egressHost + ":0";
        this.timeoutMs = timeoutMs;
        this.mediaDriver = MediaDriver.launchEmbedded(new MediaDriver.Context()
            .threadingMode(ThreadingMode.SHARED)
            .sharedIdleStrategy(new BackoffIdleStrategy())
            .dirDeleteOnShutdown(true));
        this.thread = Thread.ofPlatform().name("cluster-gateway").start(this::run);
    }

    public DirectBuffer call(String operation, Encoder encoder) throws TimeoutException {
        ContextCarrierRef carrier = new ContextCarrierRef();
        Tracer.createExitSpan(operation, carrier, peer);
        long correlationId = nextCorrelationId.incrementAndGet();
        try {
            ExpandableArrayBuffer buffer = new ExpandableArrayBuffer(512);
            int length = encoder.encode(buffer, correlationId, Sw8.read(carrier));
            CompletableFuture<DirectBuffer> future = new CompletableFuture<>();
            pending.put(correlationId, future);
            queue.add(new Request(correlationId, buffer, length,
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)));
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            ActiveSpan.error(e);
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ActiveSpan.error(e);
            throw new IllegalStateException("interrupted while waiting for cluster", e);
        } catch (ExecutionException e) {
            ActiveSpan.error(e.getCause());
            throw new IllegalStateException(e.getCause());
        } finally {
            pending.remove(correlationId);
            Tracer.stopSpan();
        }
    }

    private void run() {
        IdleStrategy idle = new BackoffIdleStrategy();
        while (running) {
            try (AeronCluster client = connect()) {
                LOG.info("connected to cluster {}, leader={}", peer, client.leaderMemberId());
                long nextKeepAliveNs = System.nanoTime();
                while (running && !client.isClosed()) {
                    int work = client.pollEgress() + sendNext(client);
                    long now = System.nanoTime();
                    if (now - nextKeepAliveNs >= 0) {
                        client.sendKeepAlive();
                        nextKeepAliveNs = now + KEEP_ALIVE_INTERVAL_NS;
                    }
                    idle.idle(work);
                }
            } catch (Exception e) {
                LOG.warn("cluster {} connection lost, reconnecting: {}", peer, e.toString());
                sleep();
            }
        }
    }

    private AeronCluster connect() {
        return AeronCluster.connect(new AeronCluster.Context()
            .aeronDirectoryName(mediaDriver.aeronDirectoryName())
            .egressListener(this)
            .egressChannel(egressChannel)
            .ingressChannel("aeron:udp?term-length=64k")
            .ingressEndpoints(ingressEndpoints));
    }

    /** 发送失败时请求留在队首，下一轮重试，直到超时。这样能平滑度过背压和 leader 切换。 */
    private int sendNext(AeronCluster client) {
        Request request = queue.peek();
        if (request == null) {
            return 0;
        }
        if (System.nanoTime() - request.deadlineNs >= 0) {
            queue.poll();
            return 1;
        }
        long result = client.offer(request.message, 0, request.length);
        if (result > 0) {
            queue.poll();
            return 1;
        }
        if (result == Publication.MAX_POSITION_EXCEEDED) {
            throw new IllegalStateException("ingress publication exhausted");
        }
        return 0;
    }

    @Override
    public void onMessage(long clusterSessionId, long timestamp, DirectBuffer buffer, int offset, int length,
                          Header header) {
        CompletableFuture<DirectBuffer> future = pending.get(Protocol.correlationId(buffer, offset));
        if (future != null) {
            byte[] copy = new byte[length];
            buffer.getBytes(offset, copy);
            future.complete(new UnsafeBuffer(copy));
        }
    }

    @Override
    public void onNewLeader(long clusterSessionId, long leadershipTermId, int leaderMemberId, String endpoints) {
        LOG.info("cluster {} new leader={}", peer, leaderMemberId);
    }

    private static void sleep() {
        try {
            Thread.sleep(RECONNECT_DELAY_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() throws InterruptedException {
        running = false;
        thread.join(5_000);
        CloseHelper.quietClose(mediaDriver);
    }
}
