package serverhaven.core;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.Collection;

/** Looks for a clash on a server's port before it starts. */
public final class PortCheck {
    private PortCheck() {}

    /** What is in the way of {@code server} starting on its port, as a sentence for the user, or null if nothing is. */
    public static String conflict(ServerInstance server, Collection<ServerInstance> all, boolean checkSystem) {
        int port = server.configuredPort();
        for (ServerInstance other : all) {
            if (other != server && other.isActive() && other.port() == port) {
                return "\"" + other.name() + "\" is " + (other.state() == ServerInstance.State.STOPPING ? "still stopping" : "running")
                        + " on port " + port + ", the port \"" + server.name() + "\" is set to use.";
            }
        }
        if (checkSystem && !isFree(port, server.configuredAddress())) {
            return "Port " + port + " is already in use by another program on this PC.";
        }
        return null;
    }

    /** Whether nothing is listening on {@code port}, tried the way a Minecraft server would listen. */
    public static boolean isFree(int port, String bindAddress) {
        try (ServerSocket socket = new ServerSocket()) {
            socket.setReuseAddress(false);
            InetAddress address = bindAddress == null || bindAddress.isBlank() ? null : InetAddress.getByName(bindAddress);
            socket.bind(new InetSocketAddress(address, port));
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
