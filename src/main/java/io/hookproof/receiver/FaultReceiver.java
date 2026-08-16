package io.hookproof.receiver;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A webhook receiver that can misbehave on purpose.
 *
 * <p>This speaks HTTP/1.1 over raw sockets rather than sitting on a server library, because half
 * the interesting faults are not expressible through a servlet or handler API. Aborting a
 * connection with a TCP reset after the status line has been written is the clearest example, and
 * it is also the fault most likely to make a delivery engine record a success that never happened.
 *
 * <p>Keep alive is supported. Producers built on Vert.x, which includes Apicurio Registry's
 * existing {@code HttpClientService}, reuse connections by default. A receiver that closed after
 * every request would quietly change the behaviour under test.
 */
public final class FaultReceiver implements AutoCloseable {

    private static final String BIND_HOST = "127.0.0.1";

    private final ServerSocket serverSocket;
    private final Thread acceptThread;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final AtomicReference<Behaviour> behaviour;
    private final AtomicLong sequence = new AtomicLong();

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition arrived = lock.newCondition();
    private final List<Delivery> deliveries = new ArrayList<>();

    private FaultReceiver(ServerSocket serverSocket, Behaviour initial) {
        this.serverSocket = serverSocket;
        this.behaviour = new AtomicReference<>(initial);
        this.acceptThread = new Thread(this::acceptLoop, "hookproof-accept");
        this.acceptThread.setDaemon(true);
        this.acceptThread.start();
    }

    /** Binds an ephemeral port on loopback. */
    public static FaultReceiver start(Behaviour behaviour) throws IOException {
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(false);
        socket.bind(new InetSocketAddress(InetAddress.getByName(BIND_HOST), 0), 128);
        return new FaultReceiver(socket, behaviour);
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    public String url() {
        return "http://" + BIND_HOST + ":" + port() + "/hook";
    }

    public void behave(Behaviour next) {
        behaviour.set(next);
    }

    /** Drops recorded deliveries without rebinding, so a check can reuse the port between phases. */
    public void clear() {
        lock.lock();
        try {
            deliveries.clear();
        } finally {
            lock.unlock();
        }
    }

    public List<Delivery> deliveries() {
        lock.lock();
        try {
            return List.copyOf(deliveries);
        } finally {
            lock.unlock();
        }
    }

    public int deliveryCount() {
        lock.lock();
        try {
            return deliveries.size();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Waits until at least {@code count} deliveries have arrived.
     *
     * @return true if the count was reached, false on timeout. Callers treat the timeout as data
     *         rather than an error, because "the producer stopped retrying" is usually the answer
     *         the check was looking for.
     */
    public boolean awaitDeliveries(int count, long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        lock.lock();
        try {
            while (deliveries.size() < count) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                arrived.awaitNanos(remaining);
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Waits until a retry sequence has genuinely finished rather than merely paused.
     *
     * <p>A fixed quiet period cannot do this job. Deciding a sequence has ended after, say, three
     * seconds of silence reports "gave up after 3 attempts" against any engine whose fourth backoff
     * step is four seconds, which is a fabricated finding about a perfectly correct producer. This
     * method was written after exactly that happened here.
     *
     * <p>So the wait adapts. It ends early once {@code expectedAtLeast} deliveries have arrived and
     * a short confirmation window has passed with no more. Failing that, it holds until the silence
     * exceeds {@code gapMultiplier} times the largest gap already observed, on the reasoning that a
     * schedule which has been doubling will not suddenly wait far longer than its own last step.
     *
     * @param expectedAtLeast how many deliveries the scenario implies, or {@link Integer#MAX_VALUE}
     *                        when the check is open ended and only the silence can end it
     */
    public List<Delivery> awaitSettled(
            int expectedAtLeast,
            long confirmQuietMillis,
            long minQuietMillis,
            double gapMultiplier,
            long maxWait) throws InterruptedException {

        long deadline = System.nanoTime() + maxWait * 1_000_000L;
        long lastChange = System.nanoTime();
        int lastSeen = 0;

        while (System.nanoTime() < deadline) {
            List<Delivery> current = deliveries();
            if (current.size() != lastSeen) {
                lastSeen = current.size();
                lastChange = System.nanoTime();
            }

            long silentMillis = (System.nanoTime() - lastChange) / 1_000_000L;

            if (lastSeen >= expectedAtLeast && silentMillis >= confirmQuietMillis) {
                return current;
            }
            if (silentMillis >= requiredQuietMillis(current, minQuietMillis, gapMultiplier)) {
                return current;
            }
            Thread.sleep(25);
        }
        return deliveries();
    }

    private static long requiredQuietMillis(List<Delivery> deliveries, long minQuiet, double multiplier) {
        long largestGapMillis = 0;
        for (int i = 1; i < deliveries.size(); i++) {
            long gap = (deliveries.get(i).receivedAtNanos() - deliveries.get(i - 1).receivedAtNanos()) / 1_000_000L;
            largestGapMillis = Math.max(largestGapMillis, gap);
        }
        return Math.max(minQuiet, (long) (largestGapMillis * multiplier));
    }

    /**
     * Waits until no new delivery has arrived for a fixed {@code quietMillis}, capped by
     * {@code maxWait}. Prefer {@link #awaitSettled} unless the expected timing is already known.
     */
    public List<Delivery> awaitQuiet(long quietMillis, long maxWait) throws InterruptedException {
        long deadline = System.nanoTime() + maxWait * 1_000_000L;
        int lastSeen = -1;
        long lastChange = System.nanoTime();
        while (System.nanoTime() < deadline) {
            int now = deliveryCount();
            if (now != lastSeen) {
                lastSeen = now;
                lastChange = System.nanoTime();
            } else if ((System.nanoTime() - lastChange) / 1_000_000L >= quietMillis) {
                break;
            }
            Thread.sleep(25);
        }
        return deliveries();
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket socket = serverSocket.accept();
                Thread worker = new Thread(() -> handleConnection(socket), "hookproof-conn-" + socket.getPort());
                worker.setDaemon(true);
                worker.start();
            } catch (IOException e) {
                if (running.get()) {
                    System.err.println("[hookproof] accept failed: " + e.getMessage());
                }
                return;
            }
        }
    }

    private void handleConnection(Socket socket) {
        boolean reused = false;
        try (socket) {
            socket.setTcpNoDelay(true);
            InputStream rawIn = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();

            while (running.get() && !socket.isClosed()) {
                Delivery delivery = readRequest(rawIn, socket.getPort(), reused);
                if (delivery == null) {
                    return; // client closed between requests, which is normal for keep alive
                }
                reused = true;

                int prior = record(delivery);
                Reaction reaction = behaviour.get().reactTo(delivery, prior);
                boolean keepGoing = apply(reaction, socket, out);
                if (!keepGoing) {
                    return;
                }
            }
        } catch (IOException e) {
            // A producer aborting mid request is itself a legitimate observation, not a tool error.
        }
    }

    private int record(Delivery delivery) {
        lock.lock();
        try {
            int prior = deliveries.size();
            deliveries.add(delivery);
            arrived.signalAll();
            return prior;
        } finally {
            lock.unlock();
        }
    }

    // ---------------------------------------------------------------- request parsing

    private Delivery readRequest(InputStream in, int remotePort, boolean reused) throws IOException {
        String requestLine = readLine(in);
        if (requestLine == null || requestLine.isEmpty()) {
            return null;
        }
        String[] parts = requestLine.split(" ", 3);
        String method = parts.length > 0 ? parts[0] : "";
        String path = parts.length > 1 ? parts[1] : "/";

        Headers headers = new Headers();
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                headers.add(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
            }
        }

        byte[] body = readBody(in, headers);
        return new Delivery(
                sequence.incrementAndGet(),
                method,
                path,
                headers,
                body,
                System.currentTimeMillis(),
                System.nanoTime(),
                remotePort,
                reused);
    }

    private byte[] readBody(InputStream in, Headers headers) throws IOException {
        boolean chunked = headers.first("Transfer-Encoding")
                .map(v -> v.toLowerCase(java.util.Locale.ROOT).contains("chunked"))
                .orElse(false);
        if (chunked) {
            return readChunkedBody(in);
        }
        int length = headers.first("Content-Length").map(Integer::parseInt).orElse(0);
        byte[] body = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(body, read, length - read);
            if (n < 0) {
                throw new IOException("truncated body, expected " + length + " got " + read);
            }
            read += n;
        }
        return body;
    }

    private byte[] readChunkedBody(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readLine(in);
            if (sizeLine == null) {
                throw new IOException("truncated chunked body");
            }
            int semi = sizeLine.indexOf(';');
            String hex = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
            int size = Integer.parseInt(hex, 16);
            if (size == 0) {
                while (true) { // consume trailers up to the terminating blank line
                    String trailer = readLine(in);
                    if (trailer == null || trailer.isEmpty()) {
                        break;
                    }
                }
                return out.toByteArray();
            }
            byte[] chunk = new byte[size];
            int read = 0;
            while (read < size) {
                int n = in.read(chunk, read, size - read);
                if (n < 0) {
                    throw new IOException("truncated chunk");
                }
                read += n;
            }
            out.write(chunk);
            readLine(in); // trailing CRLF after each chunk
        }
    }

    private String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                byte[] bytes = buffer.toByteArray();
                int length = bytes.length;
                if (length > 0 && bytes[length - 1] == '\r') {
                    length--;
                }
                return new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
            }
            buffer.write(b);
        }
        return buffer.size() == 0 ? null : buffer.toString(StandardCharsets.ISO_8859_1);
    }

    // ---------------------------------------------------------------- reactions

    /** @return true to keep the connection open for another request */
    private boolean apply(Reaction reaction, Socket socket, OutputStream out) throws IOException {
        if (reaction instanceof Reaction.Respond respond) {
            writeResponse(out, respond, true);
            return true;
        }
        if (reaction instanceof Reaction.RespondAfter after) {
            sleep(after.delayMillis());
            writeResponse(out, after.response(), true);
            return true;
        }
        if (reaction instanceof Reaction.HoldOpen hold) {
            sleep(hold.holdMillis());
            return false;
        }
        if (reaction instanceof Reaction.CloseWithoutResponse) {
            return false;
        }
        if (reaction instanceof Reaction.ResetBeforeResponse) {
            abort(socket);
            return false;
        }
        if (reaction instanceof Reaction.ResetMidBody midBody) {
            byte[] full = renderResponse(midBody.response(), false);
            int cut = Math.min(full.length, headerLength(full) + midBody.bytesBeforeReset());
            out.write(full, 0, cut);
            out.flush();
            sleep(20); // let the bytes actually leave before the reset
            abort(socket);
            return false;
        }
        if (reaction instanceof Reaction.DripBody drip) {
            byte[] full = renderResponse(drip.response(), false);
            for (int offset = 0; offset < full.length; offset += drip.chunkSize()) {
                out.write(full, offset, Math.min(drip.chunkSize(), full.length - offset));
                out.flush();
                sleep(drip.delayPerChunkMillis());
            }
            return false;
        }
        if (reaction instanceof Reaction.Malformed malformed) {
            out.write(malformed.rawBytes());
            out.flush();
            return false;
        }
        throw new IllegalStateException("unhandled reaction " + reaction);
    }

    /**
     * Forces a TCP reset rather than an orderly close. Setting the linger timeout to zero makes the
     * stack send RST instead of FIN, which is what a crashed or overloaded receiver looks like from
     * the producer's side.
     */
    private void abort(Socket socket) {
        try {
            socket.setSoLinger(true, 0);
            socket.close();
        } catch (IOException ignored) {
            // already gone
        }
    }

    private void writeResponse(OutputStream out, Reaction.Respond respond, boolean keepAlive) throws IOException {
        out.write(renderResponse(respond, keepAlive));
        out.flush();
    }

    private byte[] renderResponse(Reaction.Respond respond, boolean keepAlive) {
        byte[] body = respond.body().getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(respond.status()).append(' ')
                .append(reasonPhrase(respond.status())).append("\r\n");
        head.append("Content-Length: ").append(body.length).append("\r\n");
        if (!respond.headers().containsKey("Content-Type") && body.length > 0) {
            head.append("Content-Type: application/json\r\n");
        }
        for (Map.Entry<String, String> e : respond.headers().entrySet()) {
            head.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        }
        head.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n");
        head.append("\r\n");

        byte[] headBytes = head.toString().getBytes(StandardCharsets.ISO_8859_1);
        byte[] full = new byte[headBytes.length + body.length];
        System.arraycopy(headBytes, 0, full, 0, headBytes.length);
        System.arraycopy(body, 0, full, headBytes.length, body.length);
        return full;
    }

    private int headerLength(byte[] response) {
        for (int i = 3; i < response.length; i++) {
            if (response[i - 3] == '\r' && response[i - 2] == '\n'
                    && response[i - 1] == '\r' && response[i] == '\n') {
                return i + 1;
            }
        }
        return response.length;
    }

    private static String reasonPhrase(int status) {
        return switch (status) {
            case 200 -> "OK";
            case 201 -> "Created";
            case 202 -> "Accepted";
            case 204 -> "No Content";
            case 301 -> "Moved Permanently";
            case 302 -> "Found";
            case 307 -> "Temporary Redirect";
            case 308 -> "Permanent Redirect";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 408 -> "Request Timeout";
            case 410 -> "Gone";
            case 422 -> "Unprocessable Entity";
            case 429 -> "Too Many Requests";
            case 500 -> "Internal Server Error";
            case 502 -> "Bad Gateway";
            case 503 -> "Service Unavailable";
            case 504 -> "Gateway Timeout";
            default -> "Status";
        };
    }

    private static void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        running.set(false);
        try {
            serverSocket.close();
        } catch (IOException ignored) {
            // nothing useful to do
        }
        acceptThread.interrupt();
    }
}
