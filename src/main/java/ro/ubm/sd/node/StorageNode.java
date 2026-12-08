package ro.ubm.sd.node;

import ro.ubm.sd.common.Args;
import ro.ubm.sd.common.Protocol;

import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Set;

/**
 * Nodul de stocare. Toate nodurile ruleaza acelasi cod; oricare poate fi coordonator.
 * Pana la Etapa 5 (Bully) coordonatorul se stabileste cu --coordinator.
 *
 * Exemplu:
 *   java -cp target/classes ro.ubm.sd.node.StorageNode --id n1 --port 7001 --dir data/n1 --coordinator
 */
public class StorageNode {

    private final String id;
    private final String host;
    private final int port;
    private final Path dataDir;
    private final boolean coordinator;
    private final InetAddress group;

    public StorageNode(String id, String host, int port, Path dataDir, boolean coordinator, InetAddress group) {
        this.id = id;
        this.host = host;
        this.port = port;
        this.dataDir = dataDir;
        this.coordinator = coordinator;
        this.group = group;
    }

    public void start() throws IOException {
        Files.createDirectories(dataDir);
        String rol = coordinator ? "coordonator" : "nod de stocare";
        System.out.printf("[%s] pornit: port %d, director %s, rol: %s%n",
                id, port, dataDir, rol);
        new Discovery(id, port, group).start(); // inainte de bucla serverului, care nu se termina
        // Etapa 3: aici porneste trimiterea de heartbeat-uri.
        try (ServerSocket server = new ServerSocket(port)) {
            while (true) {
                Socket socket = server.accept();               // asteapta urmatorul client
                new Thread(() -> handle(socket)).start();      // il serveste pe un fir separat
            }
        }
    }

    /** O conexiune = o cerere: citeste antetul, raspunde, inchide. */
    private void handle(Socket socket) {
        try (socket;
             DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()))) {
            String[] h = Protocol.readHeader(in);
            switch (h[0]) {
                case "PUT" -> handlePut(h, in, out);
                case "GET" -> handleGet(h, out);
                default -> Protocol.writeHeader(out, "ERROR comanda necunoscuta: " + h[0]);
            }
        } catch (IOException e) {
            log("conexiune intrerupta: " + e.getMessage());
        }
    }

    // PUT <nume> <dimensiune> <sha256> + octeti
    private void handlePut(String[] h, DataInputStream in, DataOutputStream out) throws IOException {
        Path target = h.length == 4 ? fileIn(h[1]) : null;
        long size = h.length == 4 ? parseSize(h[2]) : -1;
        if (target == null || size < 0) {
            Protocol.writeHeader(out, "ERROR antet invalid");
            return;
        }
        Path tmp = Files.createTempFile(dataDir, h[1] + "-", ".part"); // nume unic: doua PUT simultane nu se calca
        try {
            String actual = Protocol.receiveBytes(in, size, tmp);
            if (!actual.equals(h[3])) {
                Protocol.writeHeader(out, "ERROR checksum diferit");
                return;
            }
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            log("stocat " + h[1] + " (" + size + " octeti)");
            Protocol.writeHeader(out, "STORED " + actual);
        } finally {
            Files.deleteIfExists(tmp); // dupa eroare nu ramane niciun .part
        }
    }

    // GET <nume>  ->  FILE <dimensiune> <sha256> + octeti, sau NOT_FOUND
    private void handleGet(String[] h, DataOutputStream out) throws IOException {
        Path file = h.length == 2 ? fileIn(h[1]) : null;
        if (file == null || !Files.isRegularFile(file)) {
            Protocol.writeHeader(out, "NOT_FOUND");
            return;
        }
        Protocol.writeHeader(out, "FILE " + Files.size(file) + " " + Protocol.checksum(file));
        try (InputStream data = Files.newInputStream(file)) {
            data.transferTo(out);   // pe bucati, oricat de mare e fisierul
        }
        out.flush();
        log("trimis " + h[1]);
    }

    /** Calea fisierului in directorul nodului, sau null daca numele iese din director (ex. "../x") sau e un .part. */
    private Path fileIn(String name) {
        Path dir = dataDir.toAbsolutePath().normalize();
        Path p = dir.resolve(name).normalize();
        return dir.equals(p.getParent()) && !name.endsWith(".part") ? p : null;
    }

    private static long parseSize(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void log(String msg) {
        System.out.printf("[%s] %s%n", id, msg);
    }

    public String getId() { return id; }
    public String getHost() { return host; }
    public int getPort() { return port; }
    public Path getDataDir() { return dataDir; }
    public boolean isCoordinator() { return coordinator; }

    private static void usage() {
        System.err.println("Utilizare: StorageNode --id <id> --port <port> --dir <director> "
                + "[--host <adresa>] [--group <adresa multicast>] [--coordinator]");
    }

    public static void main(String[] argv) {
        try {
            Args args = Args.parse(argv, Set.of("coordinator"));
            String id = args.require("id");
            int port = args.requireInt("port");
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("Port invalid: " + port);
            }
            Path dir = Paths.get(args.require("dir"));
            String host = args.get("host", "localhost");
            // shortcut: 17 e ales de noi; echipa k foloseste 239.255.0.k, de schimbat cand stim k
            InetAddress group = InetAddress.getByName(args.get("group", "239.255.0.17"));
            if (!group.isMulticastAddress()) {
                throw new IllegalArgumentException("--group trebuie sa fie adresa multicast: " + group.getHostAddress());
            }

            new StorageNode(id, host, port, dir, args.has("coordinator"), group).start();
        } catch (IllegalArgumentException e) {
            System.err.println("Eroare: " + e.getMessage());
            usage();
            System.exit(2);
        } catch (IOException e) {
            System.err.println("Eroare la pornire: " + e.getMessage());
            System.exit(1);
        }
    }
}