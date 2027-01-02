package upgrade;

import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.nio.serialization.genericrecord.GenericRecord;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Set;

public final class SchemaMember {
    public static void main(String[] args) throws Exception {
        var config = new Config().setClusterName(args[0]);
        config.getJetConfig().setEnabled(false);
        var net = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        config.setProperty("hazelcast.socket.bind.any", "false");
        net.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        net.getJoin().getAutoDetectionConfig().setEnabled(false);
        net.getJoin().getMulticastConfig().setEnabled(false);
        net.getJoin().getTcpIpConfig().setEnabled(false);
        var instance = Hazelcast.newHazelcastInstance(config);
        try {
            var local = instance.getCluster().getLocalMember();
            var map = instance.<String, GenericRecord>getMap("schema-" + args[1]);
            var commands = new BufferedReader(new InputStreamReader(System.in));
            String identity = " pid=" + ProcessHandle.current().pid() + " port=" + local.getAddress().getPort()
                    + " member=" + local.getUuid();
            System.out.println("RETAINED phase=ready" + identity);
            for (String phase; (phase = commands.readLine()) != null && !phase.equals("stop"); ) {
                var value = map.get("entry");
                if (!instance.getCluster().getMembers().equals(Set.of(local)) || map.size() != 1
                        || !args[1].equals(value.getString("id"))) {
                    throw new AssertionError("Unexpected cluster, key or record");
                }
                boolean added = phase.equals("candidate") || phase.equals("rollback");
                boolean wrong = phase.equals("incompatible") || phase.equals("reject");
                var names = added ? Set.of("id", "revision", "label") : Set.of("id", "revision");
                if (!value.getFieldNames().equals(names) || (added && !"new".equals(value.getString("label")))) {
                    throw new AssertionError("Unexpected Compact fields");
                }
                var revision = wrong ? value.getString("revision") : Integer.toString(value.getInt32("revision"));
                System.out.println("RETAINED phase=" + phase + identity + " revision=" + revision
                        + " label=" + (added ? "new" : "absent") + " puts=" + (1 + map.getEntryView("entry").getVersion()));
            }
        } finally {
            instance.shutdown();
        }
    }
}
