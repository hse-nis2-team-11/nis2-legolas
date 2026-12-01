import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import javax.json.Json;
import javax.json.JsonArray;
import javax.json.JsonArrayBuilder;
import javax.json.JsonObject;
import javax.json.JsonObjectBuilder;
import javax.json.stream.JsonParser;
import org.apache.zookeeper.KeeperException;
import org.apache.zookeeper.ZooKeeper;
import org.apache.zookeeper.common.PathUtils;

/** Checks the recovered namespace against the requests and responses recorded by the writer. */
public final class Checker {
    private static final class Operation {
        final long id;
        final byte[] data;
        KeeperException.Code response;

        Operation(long id, byte[] data) {
            this.id = id;
            this.data = data;
        }
    }

    private static final class Journal {
        final Map<String, Operation> byPath = new LinkedHashMap<>();
        boolean discardedTail;
    }

    public static void main(String[] args) throws IOException {
        Instant started = Instant.now();
        Path dir = Paths.get(Writer.requiredEnv("TRIAL_DIR"));
        JsonArrayBuilder findings = Json.createArrayBuilder();
        JsonObjectBuilder result = Json.createObjectBuilder().add("started_at", started.toString());
        String status = "inconclusive";
        int exitCode = 0;
        try {
            String namespace = Writer.requiredEnv("ZK_NAMESPACE");
            PathUtils.validatePath(namespace);
            if ("/".equals(namespace)) {
                throw new IllegalArgumentException("Expected a dedicated ZK_NAMESPACE");
            }
            Journal journal = readJournal(Paths.get(Writer.requiredEnv("CLIENT_JOURNAL")), namespace);
            Map<String, Operation> confirmed = new LinkedHashMap<>();
            int failed = 0;
            for (Map.Entry<String, Operation> entry : journal.byPath.entrySet()) {
                Operation op = entry.getValue();
                if (op.response == KeeperException.Code.OK) {
                    confirmed.put(entry.getKey(), op);
                } else if (definitelyRejected(op.response)) {
                    failed++;
                }
            }
            int requests = journal.byPath.size();
            result.add("requests", requests).add("confirmed", confirmed.size()).add("rejected", failed)
                    .add("unknown", requests - confirmed.size() - failed)
                    .add("discarded_journal_tail", journal.discardedTail);
            if (!confirmed.isEmpty()) {
                try (ZooKeeper zk = Ready.connect(Writer.requiredEnv("ZK_CONNECT"))) {
                    check(zk, namespace, journal.byPath, confirmed, findings);
                }
                status = "pass";
            }
        } catch (Exception e) {
            status = "error";
            exitCode = 1;
            result.add("error", e.toString());
            e.printStackTrace();
        }
        JsonArray observed = findings.build();
        if ("pass".equals(status) && !observed.isEmpty()) {
            status = "violation";
        }
        JsonObject verdict = result.add("status", status).add("findings", observed)
                .add("finished_at", Instant.now().toString()).build();
        Path temporary = Files.createTempFile(dir, ".verdict-", ".tmp");
        try {
            Files.write(temporary, (verdict.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            Files.move(temporary, dir.resolve("verdict.json"),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        System.exit(exitCode);
    }

    private static Journal readJournal(Path path, String namespace) throws IOException {
        Journal journal = new Journal();
        Map<Long, Operation> byId = new HashMap<>();
        try (InputStream input = new BufferedInputStream(Files.newInputStream(path))) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int lineNumber = 0;
            int value;
            while ((value = input.read()) != -1) {
                if (value != '\n') {
                    line.write(value);
                    continue;
                }
                addLine(line, ++lineNumber, namespace, journal, byId);
                line.reset();
            }
            journal.discardedTail = line.size() != 0;
        }
        return journal;
    }

    private static void addLine(ByteArrayOutputStream line, int number, String namespace,
                                Journal journal, Map<Long, Operation> byId) throws IOException {
        try {
            String decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(line.toByteArray())).toString();
            try (JsonParser json = Json.createParser(new StringReader(decoded))) {
                if (json.next() != JsonParser.Event.START_OBJECT) {
                    throw new IllegalArgumentException("Expected a JSON object");
                }
                JsonObject event = json.getObject();
                if (json.hasNext()) {
                    throw new IllegalArgumentException("Expected one JSON object per line");
                }
                addEvent(event, namespace, journal, byId);
            }
        } catch (IOException | RuntimeException e) {
            throw new IOException("Invalid journal at line " + number + ": " + e, e);
        }
    }

    private static void addEvent(JsonObject event, String namespace, Journal journal, Map<Long, Operation> byId) {
        long id = event.getJsonNumber("id").longValueExact();
        Instant.parse(event.getString("time"));
        switch (event.getString("event")) {
            case "request":
                String path = event.getString("path");
                PathUtils.validatePath(path);
                if (!path.startsWith(namespace + "/") || path.lastIndexOf('/') != namespace.length()) {
                    throw new IllegalArgumentException("Expected a direct child of " + namespace + ": " + path);
                }
                byte[] data = Base64.getDecoder().decode(event.getString("data_base64"));
                Operation op = new Operation(id, data);
                if (byId.putIfAbsent(id, op) != null || journal.byPath.putIfAbsent(path, op) != null) {
                    throw new IllegalArgumentException("Duplicate request ID or path: " + id + " " + path);
                }
                break;
            case "response":
                Operation request = byId.get(id);
                if (request == null || request.response != null) {
                    throw new IllegalArgumentException("Response without a pending request: " + id);
                }
                request.response = KeeperException.Code.valueOf(event.getString("code"));
                break;
            default:
                throw new IllegalArgumentException("Unknown journal event: " + event.getString("event"));
        }
    }

    private static boolean definitelyRejected(KeeperException.Code code) {
        if (code == null) {
            return false;
        }
        switch (code) {
            case NONODE:
            case NODEEXISTS:
            case BADARGUMENTS:
            case INVALIDACL:
            case NOAUTH:
            case NOCHILDRENFOREPHEMERALS:
                return true;
            default:
                return false;
        }
    }

    private static void check(ZooKeeper zk, String namespace, Map<String, Operation> issued,
                              Map<String, Operation> confirmed, JsonArrayBuilder findings) throws Exception {
        CompletableFuture<Integer> synced = new CompletableFuture<>();
        zk.sync("/", (code, path, context) -> synced.complete(code), null);
        KeeperException.Code code = KeeperException.Code.get(synced.get());
        if (code != KeeperException.Code.OK) {
            throw KeeperException.create(code, "/");
        }

        TreeSet<String> paths = new TreeSet<>(confirmed.keySet());
        try {
            for (String child : zk.getChildren(namespace, false)) {
                paths.add(namespace + "/" + child);
            }
        } catch (KeeperException.NoNodeException absent) {
            // Still read the confirmed paths so each missing record appears in the verdict.
        }
        Map<ByteBuffer, String> confirmedPayloads = new HashMap<>();
        confirmed.forEach((path, op) -> confirmedPayloads.put(ByteBuffer.wrap(op.data), path));

        for (String path : paths) {
            Operation op = issued.get(path);
            if (op == null) {
                findings.add(finding("unexpected_path", path));
                continue;
            }
            byte[] actual;
            try {
                actual = zk.getData(path, false, null);
            } catch (KeeperException.NoNodeException absent) {
                if (!confirmed.containsKey(path)) {
                    throw absent;
                }
                findings.add(finding("missing", path).add("id", op.id));
                continue;
            }
            boolean matches = Arrays.equals(op.data, actual);
            if (confirmed.containsKey(path) && !matches) {
                JsonObjectBuilder mismatch = finding("data_mismatch", path).add("id", op.id)
                        .add("expected_base64", Base64.getEncoder().encodeToString(op.data));
                if (actual == null) {
                    mismatch.addNull("actual_base64");
                } else {
                    mismatch.add("actual_base64", Base64.getEncoder().encodeToString(actual));
                }
                findings.add(mismatch);
            }
            if (!matches && actual != null) {
                String originalPath = confirmedPayloads.get(ByteBuffer.wrap(actual));
                if (originalPath != null) {
                    findings.add(finding("duplicate", path).add("original_path", originalPath));
                }
            }
        }
    }

    private static JsonObjectBuilder finding(String type, String path) {
        return Json.createObjectBuilder().add("type", type).add("path", path);
    }
}
