package com.example.apm.common;

import io.aeron.ExclusivePublication;
import io.aeron.Image;
import io.aeron.cluster.codecs.CloseReason;
import io.aeron.cluster.service.ClientSession;
import io.aeron.cluster.service.Cluster;
import io.aeron.cluster.service.ClusteredService;
import io.aeron.logbuffer.Header;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 撮合与策略引擎共用的部分：回报发送、快照读写。 */
public abstract class AbstractEngine implements ClusteredService {
    private static final int EGRESS_ATTEMPTS = 100;

    protected final Logger log = LoggerFactory.getLogger(getClass());
    private final int messageType;
    private final MutableDirectBuffer reply = new ExpandableArrayBuffer(4096);
    private Cluster cluster;

    protected AbstractEngine(int messageType) {
        this.messageType = messageType;
    }

    /** 执行业务逻辑，必须是确定性的。返回回报长度。 */
    protected abstract int process(DirectBuffer in, int offset, MutableDirectBuffer reply);

    protected abstract void writeSnapshot(SnapshotWriter writer);

    protected abstract void readSnapshotRecord(DirectBuffer buffer, int offset);

    @FunctionalInterface
    public interface SnapshotWriter {
        void write(DirectBuffer buffer, int length);
    }

    @Override
    public final void onSessionMessage(ClientSession session, long timestamp, DirectBuffer buffer, int offset,
                                       int length, Header header) {
        if (Protocol.type(buffer, offset) != messageType) {
            return;
        }
        send(session, process(buffer, offset, reply));
    }

    /** follower 上 offer 由 Aeron 模拟为成功。有限次重试，避免慢客户端拖住整个状态机。 */
    private void send(ClientSession session, int length) {
        cluster.idleStrategy().reset();
        for (int i = 0; i < EGRESS_ATTEMPTS; i++) {
            if (session.offer(reply, 0, length) > 0) {
                return;
            }
            cluster.idleStrategy().idle();
        }
        log.warn("egress to session {} dropped", session.id());
    }

    @Override
    public final void onStart(Cluster cluster, Image snapshotImage) {
        this.cluster = cluster;
        if (snapshotImage != null) {
            while (!snapshotImage.isEndOfStream()) {
                int fragments = snapshotImage.poll((buffer, offset, length, header) ->
                    readSnapshotRecord(buffer, offset), 64);
                if (fragments == 0 && snapshotImage.isClosed()) {
                    throw new IllegalStateException("snapshot image closed before end of stream");
                }
                cluster.idleStrategy().idle(fragments);
            }
        }
    }

    @Override
    public final void onTakeSnapshot(ExclusivePublication publication) {
        writeSnapshot((buffer, length) -> {
            while (true) {
                long result = publication.offer(buffer, 0, length);
                if (result > 0) {
                    return;
                }
                if (result == ExclusivePublication.CLOSED || result == ExclusivePublication.MAX_POSITION_EXCEEDED) {
                    throw new IllegalStateException("snapshot publication failed: " + result);
                }
                cluster.idleStrategy().idle();
            }
        });
    }

    @Override
    public void onRoleChange(Cluster.Role newRole) {
        log.info("role changed to {}", newRole);
    }

    @Override
    public void onSessionOpen(ClientSession session, long timestamp) {
        log.info("session {} opened", session.id());
    }

    @Override
    public void onSessionClose(ClientSession session, long timestamp, CloseReason closeReason) {
        log.info("session {} closed: {}", session.id(), closeReason);
    }

    @Override
    public void onTimerEvent(long correlationId, long timestamp) {
    }

    @Override
    public void onTerminate(Cluster cluster) {
    }
}
