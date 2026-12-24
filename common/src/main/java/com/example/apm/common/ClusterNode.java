package com.example.apm.common;

import io.aeron.ChannelUriStringBuilder;
import io.aeron.CommonContext;
import io.aeron.archive.Archive;
import io.aeron.archive.ArchiveThreadingMode;
import io.aeron.archive.client.AeronArchive;
import io.aeron.cluster.ClusteredMediaDriver;
import io.aeron.cluster.ConsensusModule;
import io.aeron.cluster.NanosecondClusterClock;
import io.aeron.cluster.service.ClusteredService;
import io.aeron.cluster.service.ClusteredServiceContainer;
import io.aeron.driver.MediaDriver;
import io.aeron.driver.ThreadingMode;
import org.agrona.ErrorHandler;
import org.agrona.concurrent.NoOpLock;
import org.agrona.concurrent.ShutdownSignalBarrier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.util.StringJoiner;

/** 启动一个 Aeron Cluster 节点。每个节点有独立 IP，因此所有节点使用相同端口。 */
public final class ClusterNode {
    private static final Logger LOG = LoggerFactory.getLogger(ClusterNode.class);

    static final int ARCHIVE_PORT = 9001;
    private static final int INGRESS_PORT = 9002;
    private static final int CONSENSUS_PORT = 9003;
    private static final int LOG_PORT = 9004;
    private static final int CATCHUP_PORT = 9005;
    private static final int LOG_CONTROL_PORT = 9006;

    private ClusterNode() {
    }

    static String ingressEndpoints(String hosts) {
        StringJoiner joiner = new StringJoiner(",");
        String[] names = hosts.split(",");
        for (int i = 0; i < names.length; i++) {
            joiner.add(i + "=" + names[i] + ":" + INGRESS_PORT);
        }
        return joiner.toString();
    }

    /** SkyWalking 中表示该集群的 peer 地址。 */
    static String peer(String hosts) {
        return hosts.replace(",", ":" + INGRESS_PORT + ",") + ":" + INGRESS_PORT;
    }

    private static String clusterMembers(String[] hosts) {
        StringJoiner members = new StringJoiner("|");
        for (int i = 0; i < hosts.length; i++) {
            members.add(i + "," + hosts[i] + ":" + INGRESS_PORT + "," + hosts[i] + ":" + CONSENSUS_PORT
                + "," + hosts[i] + ":" + LOG_PORT + "," + hosts[i] + ":" + CATCHUP_PORT
                + "," + hosts[i] + ":" + ARCHIVE_PORT);
        }
        return members.toString();
    }

    private static ErrorHandler errorHandler(String component) {
        return e -> LOG.error("{} error", component, e);
    }

    /** 阻塞直到进程收到退出信号。配置取自环境变量 CLUSTER_NODE_ID、CLUSTER_HOSTS、CLUSTER_DIR。 */
    public static void run(ClusteredService service) {
        int nodeId = Integer.parseInt(System.getenv().getOrDefault("CLUSTER_NODE_ID", "0"));
        String[] hosts = System.getenv().getOrDefault("CLUSTER_HOSTS", "localhost").split(",");
        File baseDir = new File(System.getenv().getOrDefault("CLUSTER_DIR", "cluster-data"));
        String host = hosts[nodeId];
        String anyPort = "aeron:udp?endpoint=" + host + ":0";
        String aeronDir = CommonContext.getAeronDirectoryName() + "-node" + nodeId;

        ShutdownSignalBarrier barrier = new ShutdownSignalBarrier();

        MediaDriver.Context driver = new MediaDriver.Context()
            .aeronDirectoryName(aeronDir)
            .dirDeleteOnStart(true)
            .threadingMode(ThreadingMode.SHARED)
            .termBufferSparseFile(true)
            .errorHandler(errorHandler("media-driver"))
            .terminationHook(barrier::signalAll);

        Archive.Context archive = new Archive.Context()
            .aeronDirectoryName(aeronDir)
            .archiveDir(new File(baseDir, "archive"))
            .controlChannel("aeron:udp?term-length=64k|endpoint=" + host + ":" + ARCHIVE_PORT)
            .archiveClientContext(new AeronArchive.Context().controlResponseChannel(anyPort))
            .localControlChannel("aeron:ipc?term-length=64k")
            .replicationChannel(anyPort)
            .recordingEventsEnabled(false)
            .threadingMode(ArchiveThreadingMode.SHARED);

        AeronArchive.Context archiveClient = new AeronArchive.Context()
            .lock(NoOpLock.INSTANCE)
            .controlRequestChannel(archive.localControlChannel())
            .controlResponseChannel(archive.localControlChannel())
            .aeronDirectoryName(aeronDir);

        ConsensusModule.Context consensus = new ConsensusModule.Context()
            .aeronDirectoryName(aeronDir)
            .errorHandler(errorHandler("consensus-module"))
            .clusterMemberId(nodeId)
            .clusterMembers(clusterMembers(hosts))
            .clusterDir(new File(baseDir, "cluster"))
            // 纳秒时钟：日志时间戳会作为引擎 span 的时间，见 trace-tailer
            .clusterClock(new NanosecondClusterClock())
            .ingressChannel("aeron:udp?term-length=64k")
            .logChannel(new ChannelUriStringBuilder()
                .media("udp")
                .termLength(1024 * 1024)
                .controlMode(CommonContext.MDC_CONTROL_MODE_MANUAL)
                .controlEndpoint(host + ":" + LOG_CONTROL_PORT)
                .build())
            .replicationChannel(anyPort)
            .archiveContext(archiveClient.clone())
            .terminationHook(barrier::signalAll);

        ClusteredServiceContainer.Context container = new ClusteredServiceContainer.Context()
            .aeronDirectoryName(aeronDir)
            .archiveContext(archiveClient.clone())
            .clusterDir(new File(baseDir, "cluster"))
            .clusteredService(service)
            .errorHandler(errorHandler("clustered-service"))
            .terminationHook(barrier::signalAll);

        try (barrier;
             ClusteredMediaDriver ignored = ClusteredMediaDriver.launch(driver, archive, consensus);
             ClusteredServiceContainer ignored2 = ClusteredServiceContainer.launch(container)) {
            LOG.info("cluster node {} started on {}", nodeId, host);
            barrier.await();
            LOG.info("cluster node {} stopping", nodeId);
        }
    }
}
