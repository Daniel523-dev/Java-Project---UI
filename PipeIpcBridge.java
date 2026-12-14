package frc.robot.ipc;
import pipeipc.Client;
import pipeipc.Server;
import pipeipc.SharedVars;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;
public final class PipeIpcBridge implements AutoCloseable {
    public static final class RobotVars extends SharedVars {
        public volatile Boolean ipc_available;
        public volatile String ipc_error;
        public volatile Boolean control_enabled;
        public volatile String control_probe;
        public volatile String control_probe_ack;
        public volatile Double shooter_target_rpm;
        public volatile Boolean shooter_enabled;
        public volatile String climber_direction;
        public volatile Boolean controller_emulation_enabled;
        public volatile Double controller_forward;
        public volatile Double controller_right;
        public volatile Double controller_left_x;
        public volatile Double controller_left_y;
        public volatile Double controller_right_x;
        public volatile Double controller_right_y;
        public volatile Double controller_left_trigger;
        public volatile Double controller_right_trigger;
        public volatile Double controller_dpad;
        public volatile Boolean controller_a, controller_b, controller_x, controller_y;
        public volatile Boolean controller_lb, controller_rb, controller_back, controller_start;
        public volatile Boolean controller_ls, controller_rs;
        public volatile Map<String, Object> telemetry;
        public RobotVars(Client client) { super(client); }
    }
    private Server server;
    private Client client;
    private RobotVars shared;
    private final Map<String, Field> fields = new LinkedHashMap<>();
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
            shared = new RobotVars(client);
            for (Field field : RobotVars.class.getFields()) fields.put(field.getName(), field);
            shared.ipc_available = true;
            shared.ipc_error = "";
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
        Field field = fields.get(key);
        if (field == null) return;
        try {
            if (value instanceof Number number && field.getType() == Double.class)
                value = number.doubleValue();
            field.set(shared, value);
        } catch (Throwable error) {
            fail("write", error);
        }
    }
    public synchronized Object get(String key) {
        if (!available || shared == null) return null;
        try { return shared.get(key, null); }
        catch (Throwable error) {
            fail("read", error);
            return null;
        }
    }
    public synchronized void publish(Map<String, Object> values) {
        if (!available || shared == null) return;
        shared.telemetry = new LinkedHashMap<>(values);
        shared.ipc_available = true;
        shared.ipc_error = "";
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
        fields.clear();
    }
    @Override public synchronized void close() {
        if (shared != null && available) shared.ipc_available = false;
        available = false;
        closeQuietly();
    }
}