import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.instance.BuildInfoProvider;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Set;

public final class MemberProbe {
    public static void main(String[] args) throws Exception {
        boolean seed = args.length == 2;
        Config config = new Config().setClusterName(args[0]);
        config.getJetConfig().setEnabled(false);
        config.setProperty("hazelcast.socket.bind.any", "false");
        config.setProperty("hazelcast.wait.seconds.before.join", "1");
        config.setProperty("hazelcast.max.join.seconds", "12");
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(true).setRequiredMember(seed ? null : "127.0.0.1:" + args[2]);
        var build = BuildInfoProvider.getBuildInfo();
        if (build.isEnterprise() || !build.getVersion().equals(args[1])) throw new AssertionError(build);
        System.out.println("START " + build.getVersion());
        var hz = Hazelcast.newHazelcastInstance(config);
        try {
            var cluster = hz.getCluster();
            var local = cluster.getLocalMember();
            var map = hz.<String, String>getMap("state");
            if (!local.getVersion().toString().equals(args[1])) throw new AssertionError(local);
            if (!seed) {
                if (cluster.getMembers().size() != 2 || cluster.getMembers().stream().noneMatch(m ->
                        !m.localMember() && m.getUuid().toString().equals(args[3])
                                && m.getVersion().equals(local.getVersion())) || !args[0].equals(map.get("seed"))) {
                    throw new AssertionError(cluster.getMembers());
                }
                map.set("peer", local.getUuid().toString());
                System.out.println("JOINED " + local.getUuid());
                return;
            }
            map.set("seed", args[0]);
            var input = new BufferedReader(new InputStreamReader(System.in));
            for (String phase = "ready"; phase != null && !phase.equals("stop"); phase = input.readLine()) {
                long end = System.nanoTime() + 10_000_000_000L;
                while (cluster.getMembers().size() != 1 && System.nanoTime() < end) Thread.sleep(100);
                if (!cluster.getMembers().equals(Set.of(local)) || !args[0].equals(map.get("seed"))
                        || !java.util.Objects.equals(map.get("peer"), phase.startsWith("restored:") ?
                                phase.substring(9) : null)) throw new AssertionError("Unexpected cluster or data");
                System.out.println("CHECK " + phase + " " + local.getUuid() + " " + local.getAddress().getPort());
            }
        } finally {
            hz.shutdown();
        }
    }
}
