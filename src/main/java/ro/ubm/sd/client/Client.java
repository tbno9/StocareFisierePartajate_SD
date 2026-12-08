package ro.ubm.sd.client;

import ro.ubm.sd.common.Args;
import ro.ubm.sd.common.Protocol;
import ro.ubm.sd.node.Discovery;
import ro.ubm.sd.node.Discovery.Member;

import java.io.*;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Clientul cu interfata in terminal: put, get, ls, rm, nodes, exit.
 * Etapa 2: nodes (asculta grupul), put si get direct cu nodul ales de utilizator.
 *
 * Exemplu:
 *   java -cp target/classes ro.ubm.sd.client.Client --coordinator localhost:7001
 *   > nodes
 *   > put n2 raport.pdf
 *   > get n2 raport.pdf descarcari
 */
public class Client {

    private final String coordHost;
    private final int coordPort;
    private final InetAddress group;
    private Map<String, Member> nodes = new TreeMap<>(); // lista de la ultimul "nodes"

    public Client(String coordHost, int coordPort, InetAddress group) {
        this.coordHost = coordHost;
        this.coordPort = coordPort;
        this.group = group;
    }

    public void run() throws IOException {
        System.out.printf("[client] coordonator configurat: %s:%d; comenzi: put, get, ls, rm, nodes, exit%n",
                coordHost, coordPort);

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        while (true) {
            System.out.print("> ");
            System.out.flush();
            String line = in.readLine();
            if (line == null) {
                break; // EOF (Ctrl+D / Ctrl+Z)
            }
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\\s+");
            String cmd = parts[0];
            try {
                switch (cmd) {
                    case "exit" -> {
                        System.out.println("[client] la revedere");
                        return;
                    }
                    case "nodes" -> nodes();
                    case "put" -> {
                        if (parts.length != 3) System.out.println("Utilizare: put <nod> <fisier_local> (fara spatii)");
                        else put(parts[1], Paths.get(parts[2]));
                    }
                    case "get" -> {
                        if (parts.length != 3 && parts.length != 4) {
                            System.out.println("Utilizare: get <nod> <nume> [director_destinatie]");
                        } else {
                            get(parts[1], parts[2], Paths.get(parts.length == 4 ? parts[3] : "."));
                        }
                    }
                    case "rm" -> notYet(cmd);
                    case "ls" -> notYet(cmd);
                    default -> System.out.println("Comanda necunoscuta: " + cmd
                            + " (comenzi: put, get, ls, rm, nodes, exit)");
                }
            } catch (IOException e) {
                System.out.println("[client] eroare: " + e.getMessage()); // o comanda esuata nu opreste clientul
            }
        }
    }

    /** Asculta grupul 3 s (mai mult decat intervalul de 2 s dintre anunturi) si afiseaza nodurile. */
    private void nodes() throws IOException {
        nodes = Discovery.listen(group, 3000);
        if (nodes.isEmpty()) System.out.println("[client] niciun nod auzit pe " + group.getHostAddress());
        nodes.values().forEach(System.out::println);
    }

    /** Nodul cu id-ul dat; daca nu e in lista, asculta grupul o data. */
    private Member node(String id) throws IOException {
        if (!nodes.containsKey(id)) nodes = Discovery.listen(group, 3000);
        Member m = nodes.get(id);
        if (m == null) System.out.println("[client] nod necunoscut: " + id + " (vezi nodes)");
        return m;
    }

    // PUT <nume> <dimensiune> <sha256> + octeti  ->  STORED <sha256> sau ERROR <motiv>
    private void put(String nodeId, Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            System.out.println("[client] fisier inexistent: " + file);
            return;
        }
        Member n = node(nodeId);
        if (n == null) return;
        String sha = Protocol.checksum(file);
        try (Socket socket = new Socket(n.address(), n.port());
             DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()))) {
            Protocol.writeHeader(out, "PUT " + file.getFileName() + " " + Files.size(file) + " " + sha);
            try (InputStream data = Files.newInputStream(file)) {
                data.transferTo(out); // pe bucati, oricat de mare e fisierul
            }
            out.flush();
            System.out.println(String.join(" ", Protocol.readHeader(in)));
        }
    }

    // GET <nume>  ->  FILE <dimensiune> <sha256> + octeti, sau NOT_FOUND
    private void get(String nodeId, String name, Path destDir) throws IOException {
        if (!name.equals(Paths.get(name).getFileName().toString())) {
            System.out.println("[client] numele nu poate contine directoare: " + name);
            return;
        }
        Member n = node(nodeId);
        if (n == null) return;
        try (Socket socket = new Socket(n.address(), n.port());
             DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()))) {
            Protocol.writeHeader(out, "GET " + name);
            String[] h = Protocol.readHeader(in);
            if (h.length != 3 || !h[0].equals("FILE")) {
                System.out.println(String.join(" ", h)); // NOT_FOUND sau ERROR
                return;
            }
            Files.createDirectories(destDir);
            Path target = destDir.resolve(name);
            Path tmp = Files.createTempFile(destDir, name + "-", ".part");
            try {
                String actual = Protocol.receiveBytes(in, Long.parseLong(h[1]), tmp);
                if (!actual.equals(h[2])) {
                    System.out.println("[client] checksum diferit, fisierul nu a fost salvat");
                    return;
                }
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                System.out.println("descarcat " + target + ", checksum OK");
            } catch (NumberFormatException e) {
                System.out.println("[client] raspuns invalid de la nod: " + String.join(" ", h));
            } finally {
                Files.deleteIfExists(tmp); // dupa eroare nu ramane niciun .part
            }
        }
    }

    private void notYet(String cmd) {
        System.out.println("[client] '" + cmd + "' va fi implementata in Etapa 2");
    }

    private static void usage() {
        System.err.println("Utilizare: Client --coordinator <host>:<port> [--group <adresa multicast>]");
    }

    public static void main(String[] argv) {
        try {
            Args args = Args.parse(argv, Set.of());
            String coord = args.require("coordinator");
            int sep = coord.lastIndexOf(':');
            if (sep <= 0 || sep == coord.length() - 1) {
                throw new IllegalArgumentException("--coordinator trebuie sa fie host:port, nu: " + coord);
            }
            String host = coord.substring(0, sep);
            int port = Integer.parseInt(coord.substring(sep + 1));

            InetAddress group = Discovery.parseGroup(args.get("group", Discovery.DEFAULT_GROUP));

            new Client(host, port, group).run();
        } catch (NumberFormatException e) {
            System.err.println("Eroare: portul coordonatorului nu este numar");
            usage();
            System.exit(2);
        } catch (IllegalArgumentException e) {
            System.err.println("Eroare: " + e.getMessage());
            usage();
            System.exit(2);
        } catch (IOException e) {
            System.err.println("Eroare: " + e.getMessage());
            System.exit(1);
        }
    }
}