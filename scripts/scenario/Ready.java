import java.util.concurrent.CountDownLatch;
import org.apache.zookeeper.*;
import org.apache.zookeeper.data.Stat;

/** Separate client JVM so the caller can bound connection and request time together. */
public final class Ready {
    static ZooKeeper connect(String endpoints) throws Exception {
        CountDownLatch connected = new CountDownLatch(1);
        ZooKeeper zk = new ZooKeeper(endpoints, 5000, event -> {
            if (event.getState() == Watcher.Event.KeeperState.SyncConnected) connected.countDown();
        });
        try {
            connected.await();
            return zk;
        } catch (InterruptedException e) {
            zk.close();
            throw e;
        }
    }

    public static void main(String[] args) throws Exception {
        try (ZooKeeper zk = connect(args[0])) {
            zk.getData("/", false, new Stat());
            if (args.length == 2) {
                zk.create(args[1], new byte[0], ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT);
            }
        }
    }
}
