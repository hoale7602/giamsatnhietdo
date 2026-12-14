import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Temporary opaque TCP relay for isolating Docker's LAN port forwarding.
 * TLS, certificates, MQTT authentication and payloads are unchanged. */
public final class TcpRelay {
    private static final AtomicLong sequence = new AtomicLong();
    private static final class Counts {
        final AtomicLong read = new AtomicLong(), written = new AtomicLong();
    }
    private static final class Link implements AutoCloseable {
        final long id = sequence.incrementAndGet();
        final Socket client, upstream = new Socket();
        final Counts up = new Counts(), down = new Counts();
        final AtomicBoolean closed = new AtomicBoolean();
        volatile String outcome = "EOF";
        Link(Socket client) { this.client = client; }
        public void close() {
            if (closed.compareAndSet(false, true)) {
                try { client.close(); } catch (IOException ignored) {}
                try { upstream.close(); } catch (IOException ignored) {}
            }
        }
        void report(String event) {
            System.out.printf("%s %s id=%d peer=%s upRead=%d upWritten=%d downRead=%d downWritten=%d outcome=%s%n",
                Instant.now(), event, id, client.getRemoteSocketAddress(), up.read.get(), up.written.get(),
                down.read.get(), down.written.get(), outcome);
        }
    }
    private static void copy(Socket source, Socket destination, Counts counts, Link link) {
        try {
            byte[] buffer = new byte[8192];
            InputStream input = source.getInputStream(); OutputStream output = destination.getOutputStream();
            int size;
            while ((size = input.read(buffer)) >= 0) {
                counts.read.addAndGet(size);
                output.write(buffer, 0, size);
                counts.written.addAndGet(size);
            }
        } catch (IOException error) {
            if (!link.closed.get()) link.outcome = error.getClass().getSimpleName();
        } finally { link.close(); }
    }
    public static void main(String[] args) throws Exception {
        if (args.length != 5) throw new IllegalArgumentException("listenIp listenPort upstreamHost upstreamPort stopFile");
        InetSocketAddress target = new InetSocketAddress(args[2], Integer.parseInt(args[3]));
        Path stop = Path.of(args[4]);
        if (Files.exists(stop)) throw new IllegalStateException("STOP already exists");
        Set<Link> active = ConcurrentHashMap.newKeySet();
        ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
        try (ServerSocket server = new ServerSocket()) {
            server.setReuseAddress(false);
            server.bind(new InetSocketAddress(args[0], Integer.parseInt(args[1])));
            server.setSoTimeout(1000);
            System.out.printf("%s LISTENING %s upstream=%s%n", Instant.now(), server.getLocalSocketAddress(), target);
            long nextReport = System.nanoTime();
            while (!Files.exists(stop)) {
                try {
                    Socket client = server.accept();
                    if (active.size() >= 64) { client.close(); continue; }
                    var link = new Link(client); active.add(link);
                    workers.execute(() -> {
                        try {
                            client.setTcpNoDelay(true); client.setKeepAlive(true);
                            link.upstream.connect(target, 5000);
                            link.upstream.setTcpNoDelay(true); link.upstream.setKeepAlive(true);
                            link.report("CONNECTED");
                            workers.execute(() -> copy(link.upstream, client, link.down, link));
                            copy(client, link.upstream, link.up, link);
                        } catch (IOException error) { link.outcome = error.getClass().getSimpleName(); }
                        finally { link.close(); active.remove(link); link.report("CLOSED"); }
                    });
                } catch (SocketTimeoutException ignored) {}
                if (System.nanoTime() >= nextReport) {
                    active.forEach(link -> link.report("FLOW"));
                    nextReport = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                }
            }
        } finally {
            active.forEach(Link::close); workers.shutdownNow(); workers.awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}
