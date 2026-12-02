import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Base64;
import java.util.SplittableRandom;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.json.Json;
import javax.json.JsonObject;
import javax.json.JsonObjectBuilder;
import org.apache.zookeeper.CreateMode;
import org.apache.zookeeper.KeeperException;
import org.apache.zookeeper.ZooDefs;
import org.apache.zookeeper.ZooKeeper;

/** Issues one persistent create per operation and records the result in a shared journal. */
public final class Writer {
    public static void main(String[] args) throws Exception {
        int clients = Integer.parseInt(System.getenv().getOrDefault("ZK_CLIENT_COUNT", "3"));
        int records = Integer.parseInt(System.getenv().getOrDefault("ZK_RECORD_COUNT", "90"));
        long seed = Long.parseLong(System.getenv().getOrDefault("ZK_SEED", "0"));
        if (clients <= 0 || records < clients) {
            throw new IllegalArgumentException("Expected 1 <= ZK_CLIENT_COUNT <= ZK_RECORD_COUNT");
        }
        String connect = requiredEnv("ZK_CONNECT");
        String namespace = requiredEnv("ZK_NAMESPACE");
        Path journalPath = Paths.get(requiredEnv("CLIENT_JOURNAL"));
        JsonObject config = Json.createObjectBuilder()
                .add("clients", clients).add("records", records).add("seed", seed).build();
        Path configPath = Paths.get(requiredEnv("TRIAL_DIR")).resolve("workload.json");
        Files.write(configPath, (config.toString() + "\n").getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);

        try (OutputStream journal = Files.newOutputStream(journalPath, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE)) {
            ExecutorService pool = Executors.newFixedThreadPool(clients);
            try {
                ExecutorCompletionService<Void> completed = new ExecutorCompletionService<>(pool);
                for (int id = 0; id < clients; id++) {
                    int client = id;
                    completed.submit(() -> {
                        writeRecords(connect, namespace, journal, client, clients, records, seed);
                        return null;
                    });
                }
                for (int id = 0; id < clients; id++) {
                    completed.take().get();
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    private static void writeRecords(String connect, String namespace, OutputStream journal,
                                     int client, int clients, int records, long seed) throws Exception {
        try (ZooKeeper zk = Ready.connect(connect)) {
            for (long id = client; id < records; id += clients) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException();
                }
                String path = namespace + "/record-" + id;
                long sample = new SplittableRandom(seed ^ id).nextLong();
                byte[] data = ByteBuffer.allocate(16).putLong(id).putLong(sample).array();
                append(journal, event("request", id)
                        .add("path", path).add("data_base64", Base64.getEncoder().encodeToString(data)));
                KeeperException.Code code;
                try {
                    zk.create(path, data, ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT);
                    code = KeeperException.Code.OK;
                } catch (KeeperException e) {
                    code = e.code();
                }
                append(journal, event("response", id).add("code", code.name()));
            }
        }
    }

    private static JsonObjectBuilder event(String type, long id) {
        return Json.createObjectBuilder().add("event", type).add("id", id).add("time", Instant.now().toString());
    }

    private static void append(OutputStream journal, JsonObjectBuilder event) throws IOException {
        byte[] line = (event.build().toString() + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (journal) {
            journal.write(line);
        }
    }

    static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Missing environment variable " + name);
        }
        return value;
    }
}
