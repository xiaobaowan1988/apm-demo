package com.example.apm.tailer;

import com.example.apm.clusterlog.ClusterLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** 维护到各节点 Archive 的连接，并确定可以安全读取的范围。 */
final class ClusterLogReader implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(ClusterLogReader.class);
    private static final long RECONNECT_NS = TimeUnit.SECONDS.toNanos(10);

    /**
     * @param log      从这个节点读取
     * @param position 多数节点都已落盘的位置，切主时不会被回滚
     */
    record Source(String host, ClusterLog log, long position) {
    }

    private final String aeronDirectory;
    private final List<String> hosts;
    private final Map<String, ClusterLog> connections = new HashMap<>();
    private final Map<String, Long> retryAtNs = new HashMap<>();

    ClusterLogReader(String aeronDirectory, List<String> hosts) {
        this.aeronDirectory = aeronDirectory;
        this.hosts = hosts;
    }

    /** 可达节点不足多数时返回 null。 */
    Source source() {
        List<Source> reachable = new ArrayList<>();
        for (String host : hosts) {
            ClusterLog log = connection(host);
            if (log == null) {
                continue;
            }
            try {
                reachable.add(new Source(host, log, log.recordedPosition()));
            } catch (RuntimeException e) {
                disconnect(host, e);
            }
        }
        return select(reachable, hosts.size());
    }

    /**
     * 按落盘位置从高到低排第“多数”个的节点：它的位置就是多数位置，它自己也一定拥有这些数据。
     * 写入繁忙时它通常不是 leader，因为 leader 落盘最靠前。
     */
    static Source select(List<Source> reachable, int clusterSize) {
        int majority = clusterSize / 2 + 1;
        if (reachable.size() < majority) {
            return null;
        }
        return reachable.stream()
            .sorted(Comparator.comparingLong(Source::position).reversed())
            .skip(majority - 1)
            .findFirst().orElseThrow();
    }

    private ClusterLog connection(String host) {
        ClusterLog log = connections.get(host);
        if (log != null) {
            return log;
        }
        Long retryAt = retryAtNs.get(host);
        if (retryAt != null && System.nanoTime() - retryAt < 0) {
            return null;
        }
        try {
            log = new ClusterLog(aeronDirectory, host);
            connections.put(host, log);
            LOG.info("connected to archive on {}", host);
            return log;
        } catch (RuntimeException e) {
            disconnect(host, e);
            return null;
        }
    }

    void disconnect(String host, RuntimeException cause) {
        LOG.warn("archive on {} unavailable: {}", host, cause.getMessage());
        ClusterLog log = connections.remove(host);
        if (log != null) {
            log.close();
        }
        retryAtNs.put(host, System.nanoTime() + RECONNECT_NS);
    }

    @Override
    public void close() {
        connections.values().forEach(ClusterLog::close);
    }
}
