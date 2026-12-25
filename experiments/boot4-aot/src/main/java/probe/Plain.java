package probe;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;

public final class Plain {
    public static void main(String[] args) throws Exception {
        Hello.main(args);
        var config = new ClientConfig().setClusterName(args[0]);
        config.getMetricsConfig().setEnabled(false);
        config.getNetworkConfig().addAddress(args[1]);
        config.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10000);
        var client = HazelcastClient.newHazelcastClient(config);
        try {
            var map = client.<String, String>getMap("control");
            map.put("request", args[2]);
            if (!args[2].equals(map.get("request"))) throw new IllegalStateException("Wrong value");
            System.out.println("READY " + args[2] + " " + client.getLocalEndpoint().getUuid());
            if (!("reply:" + args[2]).equals(new java.io.BufferedReader(
                    new java.io.InputStreamReader(System.in)).readLine())) throw new IllegalStateException("No reply");
            System.out.println("CLIENT_OK " + args[2] + " " + client.getLocalEndpoint().getUuid());
        } finally {
            client.shutdown();
        }
    }
}
