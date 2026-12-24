package com.example.apm.common;

import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.BackoffIdleStrategy;
import org.agrona.concurrent.IdleStrategy;
import org.agrona.concurrent.MessageHandler;
import org.agrona.concurrent.UnsafeBuffer;
import org.agrona.concurrent.ringbuffer.OneToOneRingBuffer;
import org.agrona.concurrent.ringbuffer.RingBufferDescriptor;
import org.apache.skywalking.apm.toolkit.trace.ActiveSpan;
import org.apache.skywalking.apm.toolkit.trace.Tracer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;

/**
 * 集群状态机的旁路追踪器。
 *
 * <p>状态机线程只把定长数据和 sw8 字节拷贝进无锁环形缓冲区（无分配、无阻塞，满了就丢弃），
 * 由独立线程还原上下文并创建 span。这样 SkyWalking 的对象分配和锁不会进入撮合热路径，
 * 追踪系统故障也不会影响撮合。
 *
 * <p>SkyWalking 的时间精度是毫秒，而这里的处理通常是微秒级，所以 span 本身的长度没有意义，
 * 精确耗时写在 {@code consensus.us} / {@code process.us} tag 里。
 */
public final class EngineTracer implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(EngineTracer.class);

    private static final int MSG_TYPE = 1;
    private static final int CONSENSUS_NS = 0;
    private static final int PROCESS_NS = 8;
    private static final int LOG_POSITION = 16;
    private static final int ENTITY_ID = 24;
    private static final int OUTPUT_COUNT = 32;
    private static final int SW8_LENGTH = 40;
    private static final int SW8 = 44;

    private final String operation;
    private final String entityTag;
    private final String outputTag;
    private final OneToOneRingBuffer ring = new OneToOneRingBuffer(new UnsafeBuffer(
        ByteBuffer.allocateDirect((1 << 20) + RingBufferDescriptor.TRAILER_LENGTH)));
    private final Thread thread;
    private volatile long dropped;
    private volatile boolean running = true;

    /**
     * @param operation span 名称
     * @param entityTag 业务主键的 tag 名，如 order.id
     * @param outputTag 产出数量的 tag 名，如 trades
     */
    public EngineTracer(String operation, String entityTag, String outputTag) {
        this.operation = operation;
        this.entityTag = entityTag;
        this.outputTag = outputTag;
        this.thread = Thread.ofPlatform().name("engine-tracer").daemon().start(this::run);
    }

    /**
     * 只能由状态机线程调用，且只能在 leader 上调用：follower 会执行同一条日志，
     * 重启的节点会重放历史日志，不加限制会产生重复 span。
     */
    public void record(DirectBuffer buffer, int sw8Offset, int sw8Length, long consensusNs, long processNs,
                       long logPosition, long entityId, long outputCount) {
        if (sw8Length <= 0) {
            return;
        }
        int index = ring.tryClaim(MSG_TYPE, SW8 + sw8Length);
        if (index < 0) {
            dropped++;
            return;
        }
        var out = ring.buffer();
        out.putLong(index + CONSENSUS_NS, consensusNs);
        out.putLong(index + PROCESS_NS, processNs);
        out.putLong(index + LOG_POSITION, logPosition);
        out.putLong(index + ENTITY_ID, entityId);
        out.putLong(index + OUTPUT_COUNT, outputCount);
        out.putInt(index + SW8_LENGTH, sw8Length);
        out.putBytes(index + SW8, buffer, sw8Offset, sw8Length);
        ring.commit(index);
    }

    private void run() {
        IdleStrategy idle = new BackoffIdleStrategy();
        MessageHandler handler = this::report;
        long reportedDrops = 0;
        while (running) {
            int work = ring.read(handler, 64);
            if (work == 0 && dropped != reportedDrops) {
                reportedDrops = dropped;
                LOG.warn("trace ring buffer full, {} spans dropped in total", reportedDrops);
            }
            idle.idle(work);
        }
    }

    private void report(int type, MutableDirectBuffer buffer, int index, int length) {
        try {
            String sw8 = buffer.getStringWithoutLengthAscii(index + SW8, buffer.getInt(index + SW8_LENGTH));
            Tracer.createEntrySpan(operation, Sw8.toCarrier(sw8));
            try {
                ActiveSpan.tag(entityTag, Long.toString(buffer.getLong(index + ENTITY_ID)));
                ActiveSpan.tag(outputTag, Long.toString(buffer.getLong(index + OUTPUT_COUNT)));
                ActiveSpan.tag("consensus.us", micros(buffer.getLong(index + CONSENSUS_NS)));
                ActiveSpan.tag("process.us", micros(buffer.getLong(index + PROCESS_NS)));
                ActiveSpan.tag("cluster.log_position", Long.toString(buffer.getLong(index + LOG_POSITION)));
            } finally {
                Tracer.stopSpan();
            }
        } catch (RuntimeException e) {
            LOG.warn("failed to report engine span", e);
        }
    }

    private static String micros(long nanos) {
        return Double.toString(nanos / 1_000.0);
    }

    @Override
    public void close() {
        running = false;
    }
}
