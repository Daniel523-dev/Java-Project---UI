package frc.robot.ipc;
import pipeipc.Client;
import pipeipc.Server;
import pipeipc.SharedVars;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
public final class PipeIpcBridge implements AutoCloseable {
    private Server server;
    private Client client;
    private SharedVars shared;
    private boolean available;
    public PipeIpcBridge(String name) {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            System.err.println("PipeIPC disabled: its native transport uses Windows named pipes.");
            return;
        }
        try {
            server = new Server(name);
            server.start();
            client = new Client(name);
            client.connect();
            shared = new SharedVars(client);
            shared.set("ipc_available", true);
            shared.set("ipc_error", "");
            available = true;
            System.out.println("PipeIPC connected: " + name);
        } catch (Throwable error) {
            available = false;
            closeQuietly();
            System.err.println("PipeIPC unavailable: " + rootCause(error));
        }
    }
    public synchronized boolean isAvailable() { return available; }
    public synchronized void set(String key, Object value) {
        if (!available || shared == null) return;
        try { write(key, value); }
        catch (Throwable error) { fail("write", error); }
    }
    public synchronized Object get(String key) {
        if (!available || shared == null) return null;
        try { return read(key); }
        catch (Throwable error) {
            fail("read", error);
            return null;
        }
    }
    public synchronized void publish(Map<String, Object> values) {
        set("telemetry", new LinkedHashMap<>(values));
        set("ipc_available", true);
        set("ipc_error", "");
    }
    // SharedVars.get throws for a key nobody has written yet, so check first.
    private Object read(String key) { return shared.contains(key) ? shared.get(key) : null; }
    // Every set is sent over the pipe, so skip values that have not changed.
    private void write(String key, Object value) {
        if (!Objects.equals(value, read(key))) shared.set(key, value);
    }
    private void fail(String operation, Throwable error) {
        available = false;
        System.err.println("PipeIPC " + operation + " failed: " + rootCause(error));
        closeQuietly();
    }
    private static Throwable rootCause(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        return error;
    }
    private void closeQuietly() {
        try { if (shared != null) shared.close(); } catch (Throwable ignored) {}
        try { if (client != null) client.close(); } catch (Throwable ignored) {}
        try { if (server != null) server.close(); } catch (Throwable ignored) {}
        shared = null;
        client = null;
        server = null;
    }
    @Override public synchronized void close() {
        set("ipc_available", false);
        available = false;
        closeQuietly();
    }
}