import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import pipeipc.Client;
import pipeipc.SharedVars;

/**
 * The PipeIPC side of the dashboard: the Java equivalent of test_control.py.
 * Every PipeIPC call runs on one background thread. Public methods are safe to
 * call from the Swing thread, and listener callbacks arrive on the Swing thread.
 */
public final class RobotLink {
    public static final String PIPE_NAME = "robot-backend";
    public static final double MAX_RPM = 5000.0;

    public enum State { DISCONNECTED, CONNECTING, CONNECTED }

    /** What the UI needs to draw. Telemetry is empty until connected. */
    public record Status(State state, boolean enabled, boolean emulating, boolean shooterOn,
                         Integer climberTarget, Map<String, Object> telemetry, Map<String, Object> controller) {}

    public interface Listener {
        void onStatus(Status status);
        void onMessage(String message);
    }

    /**
     * Everything this UI writes. PipeIPC shares each public field automatically.
     * Values it only reads (telemetry, acknowledgements) are deliberately not declared.
     */
    public static final class ControlVars extends SharedVars {
        public volatile String control_probe;
        public volatile Boolean control_enabled;
        public volatile Double shooter_target_rpm;
        public volatile Boolean shooter_enabled;
        public volatile String climber_direction;
        public volatile Boolean controller_emulation_enabled;
        public volatile Double controller_left_x, controller_left_y, controller_right_x, controller_right_y;
        public volatile Double controller_left_trigger, controller_right_trigger, controller_dpad;
        public volatile Boolean controller_a, controller_b, controller_x, controller_y;
        public volatile Boolean controller_lb, controller_rb, controller_back, controller_start;
        public volatile Boolean controller_ls, controller_rs;
        public ControlVars(Client client) { super(client); }
    }

    private static final String[] AXES = {
        "controller_left_x", "controller_left_y", "controller_right_x", "controller_right_y",
        "controller_left_trigger", "controller_right_trigger"};
    private static final String[][] BUTTONS = {
        {"a", "controller_a"}, {"b", "controller_b"}, {"x", "controller_x"}, {"y", "controller_y"},
        {"left_bumper", "controller_lb"}, {"right_bumper", "controller_rb"}, {"back", "controller_back"},
        {"start", "controller_start"}, {"left_stick", "controller_ls"}, {"right_stick", "controller_rs"}};

    private static final long TICK_MS = 50;
    private static final long PROBE_INTERVAL_NS = TimeUnit.SECONDS.toNanos(1);
    private static final long PROBE_TIMEOUT_NS = TimeUnit.SECONDS.toNanos(3);

    private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "robot-link");
        t.setDaemon(true);
        return t;
    });
    private final Listener listener;
    private final Set<String> pressed = ConcurrentHashMap.newKeySet();
    private volatile Keymap keymap;

    // Everything below is touched only on the io thread.
    private Client client;
    private ControlVars shared;
    private final Map<String, Object> wanted = new LinkedHashMap<>();
    private State state = State.DISCONNECTED;
    private boolean enabled, emulating, shooterOn;
    private Integer climberTarget;
    private ScheduledFuture<?> tick, keys, publisher;
    private double refreshHz = 10;
    private String probe;
    private long probeSentAt, lastAckAt;

    public RobotLink(Listener listener, Keymap keymap) {
        this.listener = listener;
        this.keymap = keymap;
    }

    // ---------------------------------------------------------------- keyboard input

    public void keyDown(Set<String> names) { pressed.addAll(names); }
    public void keyUp(Set<String> names) { pressed.removeAll(names); }
    public void releaseAllKeys() { pressed.clear(); }
    public void setKeymap(Keymap keymap) { this.keymap = keymap; }

    // ---------------------------------------------------------------- commands

    public void connect() {
        io.execute(() -> {
            if (state != State.DISCONNECTED) return;
            state = State.CONNECTING;
            publish();
            message("Connecting to " + PIPE_NAME + "...");
            try {
                open();
                state = State.CONNECTED;
                tick = io.scheduleWithFixedDelay(this::tick, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
                startPublisher();
                message("Connected. Press Enable to take control.");
            } catch (Throwable error) {
                release();
                message("Could not connect: " + describe(error));
            }
            publish();
        });
    }

    public void disconnect() { io.execute(() -> drop("Disconnected. Controller zeroed, mechanisms commanded to stop.")); }

    public void enable() {
        command(() -> {
            put("shooter_enabled", false);
            put("climber_direction", "STOP");
            put("control_enabled", true);
            enabled = true;
            shooterOn = false;
            climberTarget = null;
            message("Remote control enabled.");
        });
    }

    public void disable() {
        command(() -> {
            stopAll(true);
            message("Remote control disabled.");
        });
    }

    /** Stops both mechanisms and the keyboard controller, but leaves remote control enabled. */
    public void stopMechanisms() {
        command(() -> {
            if (emulating) endKeyboard();
            stopAll(false);
            message("Mechanisms stopped.");
        });
    }

    /** Stops both mechanisms, ends keyboard emulation and gives up control. */
    public void estop() {
        command(() -> {
            stopAll(true);
            message("E-STOP: mechanisms stopped and remote control disabled.");
        });
    }

    public void setShooterTarget(double rpm) {
        command(() -> {
            double value = Math.max(0, Math.min(MAX_RPM, rpm));
            put("shooter_target_rpm", value);
            if (value == 0 && shooterOn) {
                shooterOn = false;
                put("shooter_enabled", false);
            }
        });
    }

    public void setShooterOn(boolean on) {
        command(() -> {
            if (on && !canDrive()) return;
            if (on && number(read("shooter_target_rpm")) <= 0) {
                message("Set a positive RPM first.");
                return;
            }
            put("shooter_enabled", on);
            shooterOn = on;
        });
    }

    /** Manual climber control: EXTEND, RETRACT or STOP. Cancels any slider target. */
    public void setClimberDirection(String direction) {
        command(() -> {
            if (!direction.equals("STOP") && !canDrive()) return;
            climberTarget = null;
            put("climber_direction", direction);
        });
    }

    /** Drives the climber until the reported extension reaches the target percentage. */
    public void moveClimberTo(int percent) {
        command(() -> {
            if (!canDrive()) return;
            climberTarget = Math.max(0, Math.min(100, percent));
            seekClimber();
        });
    }

    public void startKeyboard(double hz) {
        command(() -> {
            if (emulating) return;
            if (!enabled) {
                message("Enable control before turning on the keyboard controller.");
                return;
            }
            double rate = Math.max(5, Math.min(100, hz));
            climberTarget = null;
            shooterOn = false;
            put("shooter_enabled", false);
            put("climber_direction", "STOP");
            zeroController();
            // The backend ignores STOP once emulation is on, so let a robot loop apply it first.
            pause(100);
            put("controller_emulation_enabled", true);
            emulating = true;
            keys = io.scheduleWithFixedDelay(this::pollKeys, 0, Math.round(1_000_000 / rate), TimeUnit.MICROSECONDS);
            message(String.format("Keyboard controller active at %.0f Hz. Keys work while this window is focused.", rate));
        });
    }

    public void stopKeyboard() {
        command(() -> {
            endKeyboard();
            message("Keyboard controller off.");
        });
    }

    /** How often the UI is refreshed: the "watch" rate. */
    public void setRefreshRate(double hz) {
        io.execute(() -> {
            refreshHz = Math.max(0.2, Math.min(20, hz));
            if (state == State.CONNECTED) startPublisher();
        });
    }

    /** Hands a sorted copy of every shared variable to the consumer on the Swing thread. */
    public void requestVariables(Consumer<Map<String, Object>> consumer) {
        command(() -> {
            Map<String, Object> copy = new TreeMap<>(shared.snapshot());
            SwingUtilities.invokeLater(() -> consumer.accept(copy));
        });
    }

    /** Leaves the robot safe and closes the link. Blocks briefly; used on window close. */
    public void shutdown() {
        io.execute(() -> drop("Closing."));
        io.shutdown();
        try {
            io.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------- io thread

    private void open() throws InterruptedException {
        client = new Client(PIPE_NAME);
        client.connect();
        shared = new ControlVars(client);
        pause(100); // Let the first background sync finish before assigning fields.

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline && !Boolean.TRUE.equals(read("ipc_available"))) Thread.sleep(50);
        if (!Boolean.TRUE.equals(read("ipc_available")))
            throw new IllegalStateException("Backend IPC not detected. Start simulateJavaRelease.");

        sendProbe();
        deadline = System.nanoTime() + PROBE_TIMEOUT_NS;
        while (System.nanoTime() < deadline && !probe.equals(read("control_probe_ack"))) Thread.sleep(20);
        if (!probe.equals(read("control_probe_ack")))
            throw new IllegalStateException("Java did not acknowledge the PipeIPC test.");
        lastAckAt = System.nanoTime();

        put("shooter_target_rpm", 0.0);
        put("shooter_enabled", false);
        put("climber_direction", "STOP");
        put("controller_emulation_enabled", false);
        put("control_enabled", false);
        zeroController();
    }

    private void tick() {
        try {
            reassert();
            if (!client.isConnected() || !Boolean.TRUE.equals(read("ipc_available"))) {
                drop("Lost the robot backend.");
                return;
            }
            long now = System.nanoTime();
            if (probe.equals(read("control_probe_ack"))) lastAckAt = now;
            if (now - lastAckAt >= PROBE_TIMEOUT_NS) {
                drop("The robot backend stopped responding.");
                return;
            }
            if (now - probeSentAt >= PROBE_INTERVAL_NS) sendProbe();
            seekClimber();
        } catch (Throwable error) {
            drop("Link error: " + describe(error));
        }
    }

    private void sendProbe() {
        probe = "gui-" + System.nanoTime();
        probeSentAt = System.nanoTime();
        put("control_probe", probe);
    }

    private void seekClimber() {
        if (climberTarget == null) return;
        Object value = telemetry().get("climber.extension");
        if (!(value instanceof Number n)) return;
        double extension = n.doubleValue();
        Object current = read("climber_direction");
        boolean arrived = Math.abs(extension - climberTarget) < 0.5
            || ("EXTEND".equals(current) && extension >= climberTarget)
            || ("RETRACT".equals(current) && extension <= climberTarget);
        if (arrived) {
            put("climber_direction", "STOP");
            climberTarget = null;
        } else {
            put("climber_direction", extension < climberTarget ? "EXTEND" : "RETRACT");
        }
    }

    private void pollKeys() {
        try {
            Keymap map = keymap;
            double lx = axis(map, "left_stick", "x_negative", "x_positive");
            double ly = axis(map, "left_stick", "y_negative", "y_positive");
            double rx = axis(map, "right_stick", "x_negative", "x_positive");
            double ry = axis(map, "right_stick", "y_negative", "y_positive");
            double left = Math.max(1, Math.hypot(lx, ly));
            double right = Math.max(1, Math.hypot(rx, ry));
            put("controller_left_x", lx / left);
            put("controller_left_y", ly / left);
            put("controller_right_x", rx / right);
            put("controller_right_y", ry / right);
            put("controller_dpad", (double) dpad(
                down(map, "dpad", "up"), down(map, "dpad", "right"),
                down(map, "dpad", "down"), down(map, "dpad", "left")));
            for (String[] button : BUTTONS) put(button[1], down(map, "buttons", button[0]));
            put("controller_left_trigger", down(map, "buttons", "left_trigger") ? 1.0 : 0.0);
            put("controller_right_trigger", down(map, "buttons", "right_trigger") ? 1.0 : 0.0);
        } catch (Throwable error) {
            drop("Keyboard polling failed: " + describe(error));
        }
    }

    private boolean down(Keymap map, String group, String control) { return pressed.contains(map.get(group, control)); }

    private double axis(Keymap map, String group, String negative, String positive) {
        return (down(map, group, positive) ? 1.0 : 0.0) - (down(map, group, negative) ? 1.0 : 0.0);
    }

    private static int dpad(boolean up, boolean right, boolean down, boolean left) {
        if (up && right) return 45;
        if (down && right) return 135;
        if (down && left) return 225;
        if (up && left) return 315;
        if (up) return 0;
        if (right) return 90;
        if (down) return 180;
        if (left) return 270;
        return -1;
    }

    private void zeroController() {
        for (String axis : AXES) put(axis, 0.0);
        put("controller_dpad", -1.0);
        for (String[] button : BUTTONS) put(button[1], false);
    }

    private void endKeyboard() {
        if (keys != null) keys.cancel(false);
        keys = null;
        emulating = false;
        put("controller_emulation_enabled", false);
        zeroController();
    }

    private void stopAll(boolean disable) {
        climberTarget = null;
        shooterOn = false;
        put("shooter_enabled", false);
        put("climber_direction", "STOP");
        if (disable) {
            endKeyboard();
            put("control_enabled", false);
            enabled = false;
        }
    }

    /** Sliders and buttons only work while enabled and not emulating, matching the backend. */
    private boolean canDrive() {
        if (!enabled) message("Enable control first.");
        else if (emulating) message("Turn the keyboard controller off to use the on-screen controls.");
        return enabled && !emulating;
    }

    private void drop(String why) {
        if (state == State.DISCONNECTED) return;
        try {
            stopAll(true);
            pause(50);
            reassert();
            pause(100);
        } catch (Throwable error) {
            message("Cleanup warning: " + describe(error));
        }
        release();
        message(why);
        publish();
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void release() {
        for (ScheduledFuture<?> task : new ScheduledFuture<?>[] {tick, keys, publisher}) {
            if (task != null) task.cancel(false);
        }
        tick = keys = publisher = null;
        try { if (shared != null) shared.close(); } catch (Throwable ignored) { /* already gone */ }
        try { if (client != null) client.close(); } catch (Throwable ignored) { /* already gone */ }
        shared = null;
        client = null;
        wanted.clear();
        state = State.DISCONNECTED;
        enabled = emulating = shooterOn = false;
        climberTarget = null;
    }

    private void command(Runnable action) {
        io.execute(() -> {
            if (state != State.CONNECTED) {
                message("Not connected.");
                publish();
                return;
            }
            try {
                action.run();
                publish();
            } catch (Throwable error) {
                drop("Link error: " + describe(error));
            }
        });
    }

    private void startPublisher() {
        if (publisher != null) publisher.cancel(false);
        publisher = io.scheduleWithFixedDelay(() -> {
            try {
                publish();
            } catch (Throwable error) {
                drop("Link error: " + describe(error));
            }
        }, 0, Math.round(1000 / refreshHz), TimeUnit.MILLISECONDS);
    }

    private void publish() {
        Map<String, Object> controller = new LinkedHashMap<>();
        if (emulating) {
            for (String axis : AXES) controller.put(axis, read(axis));
            controller.put("controller_dpad", read("controller_dpad"));
            for (String[] button : BUTTONS) controller.put(button[1], read(button[1]));
        }
        Status status = new Status(state, enabled, emulating, shooterOn, climberTarget,
            state == State.CONNECTED ? telemetry() : Map.of(), controller);
        SwingUtilities.invokeLater(() -> listener.onStatus(status));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> telemetry() {
        return read("telemetry") instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private Object read(String key) { return shared == null ? null : shared.get(key); }

    /** Assigns a ControlVars field. PipeIPC only sends it if the value changed. */
    private void put(String key, Object value) {
        if (!key.equals("control_probe")) wanted.put(key, value);
        assign(key, value);
    }

    /**
     * SharedVars can overwrite a field assigned while it is applying an incoming update,
     * which would silently lose a command. Re-apply anything that did not stick.
     */
    private void reassert() { wanted.forEach(this::assign); }

    private void assign(String key, Object value) {
        try {
            Field field = ControlVars.class.getField(key);
            if (!value.equals(field.get(shared))) field.set(shared, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("No shared field named " + key, e);
        }
    }

    private static double number(Object value) { return value instanceof Number n ? n.doubleValue() : 0; }

    private void message(String text) { SwingUtilities.invokeLater(() -> listener.onMessage(text)); }

    private static String describe(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }
}
