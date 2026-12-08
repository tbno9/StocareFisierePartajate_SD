package ro.ubm.sd.node;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Descoperirea nodurilor prin UDP multicast: anunta nodul la fiecare 2 s cu
 * HELLO;<id>;<port TCP> si tine tabela nodurilor auzite.
 */
public class Discovery {

    public static final int PORT = 4446;
    // shortcut: 17 e ales de noi; echipa k foloseste 239.255.0.k, de schimbat cand stim k
    public static final String DEFAULT_GROUP = "239.255.0.17";
    private static final long INTERVAL_MS = 2000;

    /** Un nod auzit pe grup. Adresa vine din datagrama, nu din mesaj. */
    public record Member(String id, InetAddress address, int port, long lastSeen) {
        @Override
        public String toString() {
            return id + "@" + address.getHostAddress() + ":" + port;
        }
    }

    private final String selfId;
    private final int tcpPort;
    private final InetSocketAddress group;
    private final Map<String, Member> members = new ConcurrentHashMap<>();

    public Discovery(String selfId, int tcpPort, InetAddress groupAddress) {
        this.selfId = selfId;
        this.tcpPort = tcpPort;
        this.group = new InetSocketAddress(groupAddress, PORT);
    }

    /** Intra in grup si porneste firele de anunt si de ascultare; revine imediat. */
    public void start() throws IOException {
        MulticastSocket socket = new MulticastSocket(PORT);
        socket.setTimeToLive(1);         // anunturile raman in reteaua locala
        socket.joinGroup(group, null);   // null = interfata implicita
        daemon(() -> announceLoop(socket));
        daemon(() -> listenLoop(socket));
    }

    /** Valideaza argumentul --group (folosit de nod si de client). */
    public static InetAddress parseGroup(String text) throws IOException {
        InetAddress group = InetAddress.getByName(text);
        if (!group.isMulticastAddress()) {
            throw new IllegalArgumentException("--group trebuie sa fie adresa multicast: " + group.getHostAddress());
        }
        return group;
    }

    /** Asculta grupul timp de millis ms, fara sa se anunte (pentru client). Rezultat ordonat dupa id. */
    public static Map<String, Member> listen(InetAddress groupAddress, long millis) throws IOException {
        Map<String, Member> found = new TreeMap<>();
        InetSocketAddress group = new InetSocketAddress(groupAddress, PORT);
        try (MulticastSocket socket = new MulticastSocket(PORT)) {
            socket.joinGroup(group, null);
            byte[] buffer = new byte[1500];
            long end = System.currentTimeMillis() + millis;
            for (long left = millis; left > 0; left = end - System.currentTimeMillis()) {
                socket.setSoTimeout((int) left);
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException e) {
                    break;
                }
                Member m = parse(new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8),
                        packet.getAddress());
                if (m != null) found.put(m.id(), m);
            }
            socket.leaveGroup(group, null);
        }
        return found;
    }

    /** Nodurile cunoscute (Etapa 3 le va elimina pe cele tacute, dupa lastSeen). */
    public Collection<Member> members() {
        return members.values();
    }

    private void announceLoop(MulticastSocket socket) {
        byte[] data = ("HELLO;" + selfId + ";" + tcpPort).getBytes(StandardCharsets.UTF_8);
        while (true) {
            try {
                socket.send(new DatagramPacket(data, data.length, group));
                Thread.sleep(INTERVAL_MS);
            } catch (IOException e) {
                log("eroare la anunt: " + e.getMessage()); // un anunt pierdut nu conteaza, vine altul
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void listenLoop(MulticastSocket socket) {
        byte[] buffer = new byte[1500];
        while (true) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                Member m = parse(new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8),
                        packet.getAddress());
                if (m == null || m.id().equals(selfId)) continue; // mesaj strain sau anuntul propriu
                if (members.put(m.id(), m) == null) {
                    log("nod descoperit: " + m + " (cunosc acum " + members.size() + ")");
                }
            } catch (IOException e) {
                log("eroare la ascultare: " + e.getMessage());
            }
        }
    }

    /** HELLO;<id>;<port> -> Member, sau null daca mesajul nu are formatul asteptat. */
    static Member parse(String text, InetAddress from) {
        String[] p = text.split(";");
        if (p.length != 3 || !p[0].equals("HELLO") || p[1].isEmpty()) return null;
        try {
            int port = Integer.parseInt(p[2]);
            return port >= 1 && port <= 65535 ? new Member(p[1], from, port, System.currentTimeMillis()) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void daemon(Runnable r) {
        Thread t = new Thread(r, "discovery-" + selfId);
        t.setDaemon(true); // nu tine procesul in viata singur
        t.start();
    }

    private void log(String msg) {
        System.out.printf("[%s] %s%n", selfId, msg);
    }
}
