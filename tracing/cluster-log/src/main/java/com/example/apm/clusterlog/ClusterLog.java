package com.example.apm.clusterlog;

import io.aeron.Aeron;
import io.aeron.FragmentAssembler;
import io.aeron.Subscription;
import io.aeron.archive.client.AeronArchive;
import io.aeron.cluster.ConsensusModule;
import io.aeron.cluster.client.AeronCluster;
import io.aeron.cluster.codecs.MessageHeaderDecoder;
import io.aeron.cluster.codecs.SessionMessageHeaderDecoder;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.BackoffIdleStrategy;
import org.agrona.concurrent.IdleStrategy;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.concurrent.TimeUnit;

/**
 * 从某个节点的 Archive 读取 Raft 日志。只请求回放，不加入集群，不产生会话，也不经过状态机线程。
 *
 * <p>Archive 里包含已落盘但尚未提交的消息，这类消息在切主时可能被回滚；需要区分时由调用方限定读取范围。
 */
public final class ClusterLog implements AutoCloseable {
    /** 引擎节点的 Archive 控制端口，与业务的 ClusterNode 一致。 */
    private static final int ARCHIVE_PORT = 9001;
    private static final int REPLAY_STREAM_ID = 1000;
    private static final long TIMEOUT_NS = TimeUnit.SECONDS.toNanos(5);

    @FunctionalInterface
    public interface MessageHandler {
        /**
         * @param position    消息结束处的日志位置，在集群的各个节点上都相同
         * @param timestampNs leader 写入日志的时间。要求引擎使用纳秒的集群时钟
         */
        void onMessage(long position, long timestampNs, long sessionId, DirectBuffer buffer, int offset, int length);
    }

    private final AeronArchive archive;
    private final String localChannel;
    private final long recordingId;
    private final MessageHeaderDecoder messageHeader = new MessageHeaderDecoder();
    private final SessionMessageHeaderDecoder sessionHeader = new SessionMessageHeaderDecoder();

    /** @param aeronDirectory 本地 MediaDriver 的目录，由调用方管理 */
    public ClusterLog(String aeronDirectory, String host) {
        try {
            localChannel = "aeron:udp?endpoint=" + InetAddress.getLocalHost().getHostAddress() + ":0";
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
        archive = AeronArchive.connect(new AeronArchive.Context()
            .aeronDirectoryName(aeronDirectory)
            .messageTimeoutNs(TIMEOUT_NS)
            .controlRequestChannel("aeron:udp?endpoint=" + host + ":" + ARCHIVE_PORT)
            .controlResponseChannel(localChannel));
        try {
            recordingId = findLogRecording();
        } catch (RuntimeException e) {
            archive.close();
            throw e;
        }
    }

    /** 可能存在多份日志录制（例如节点重新复制过日志），取最新的一份。 */
    private long findLogRecording() {
        long[] latest = {-1};
        archive.listRecordings(0, Integer.MAX_VALUE, (controlSessionId, correlationId, id, startTimestamp,
            stopTimestamp, startPosition, stopPosition, initialTermId, segmentFileLength, termBufferLength, mtuLength,
            sessionId, streamId, strippedChannel, originalChannel, sourceIdentity) -> {
            if (streamId == ConsensusModule.Configuration.LOG_STREAM_ID_DEFAULT) {
                latest[0] = Math.max(latest[0], id);
            }
        });
        if (latest[0] < 0) {
            throw new IllegalStateException("no cluster log recording found");
        }
        return latest[0];
    }

    /** 日志清理后会大于 0。 */
    public long startPosition() {
        return archive.getStartPosition(recordingId);
    }

    /** 该节点已落盘的位置。 */
    public long recordedPosition() {
        return archive.getMaxRecordedPosition(recordingId);
    }

    /**
     * 读取 [from, to) 之间的会话消息。日志里的会话开关、任期、定时器等事件不会回调。
     *
     * @return 下次应该从哪里继续。{@code to} 落在一条分片消息中间时，会小于 {@code to}
     */
    public long replay(long from, long to, MessageHandler handler) {
        if (to <= from) {
            return from;
        }
        long[] completed = {from};
        FragmentAssembler assembler = new FragmentAssembler((buffer, offset, length, header) -> {
            dispatch(header.position(), buffer, offset, handler, length);
            completed[0] = header.position();
        });
        IdleStrategy idle = new BackoffIdleStrategy();
        Aeron aeron = archive.context().aeron();
        try (Subscription subscription = aeron.addSubscription(localChannel, REPLAY_STREAM_ID)) {
            // 端口由系统分配，回放请求里必须带上实际端口
            String resolvedChannel;
            long lastProgressNs = System.nanoTime();
            while ((resolvedChannel = subscription.tryResolveChannelEndpointPort()) == null) {
                checkStalled(lastProgressNs, from, to);
                idle.idle();
            }
            archive.startReplay(recordingId, from, to - from, resolvedChannel, REPLAY_STREAM_ID);

            long position = from;
            while (position < to) {
                int fragments = subscription.poll(assembler, 64);
                if (subscription.imageCount() > 0 && subscription.imageAtIndex(0).position() > position) {
                    position = subscription.imageAtIndex(0).position();
                    lastProgressNs = System.nanoTime();
                }
                checkStalled(lastProgressNs, position, to);
                idle.idle(fragments);
            }
        }
        return completed[0];
    }

    private static void checkStalled(long lastProgressNs, long position, long to) {
        if (System.nanoTime() - lastProgressNs > TIMEOUT_NS) {
            throw new IllegalStateException("replay stalled at position " + position + " of " + to);
        }
    }

    private void dispatch(long position, DirectBuffer buffer, int offset, MessageHandler handler, int length) {
        messageHeader.wrap(buffer, offset);
        if (messageHeader.schemaId() != MessageHeaderDecoder.SCHEMA_ID
            || messageHeader.templateId() != SessionMessageHeaderDecoder.TEMPLATE_ID) {
            return;
        }
        sessionHeader.wrap(buffer, offset + MessageHeaderDecoder.ENCODED_LENGTH,
            messageHeader.blockLength(), messageHeader.version());
        handler.onMessage(position, sessionHeader.timestamp(), sessionHeader.clusterSessionId(), buffer,
            offset + AeronCluster.SESSION_HEADER_LENGTH, length - AeronCluster.SESSION_HEADER_LENGTH);
    }

    @Override
    public void close() {
        archive.close();
    }
}
