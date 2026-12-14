import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import javax.swing.*;
import javax.swing.event.*;

public class GUI extends JFrame implements RobotLink.Listener {

    private static final Color OK = new Color(0x1B7F3B);
    private static final Color WARN = new Color(0x9A5B00);
    private static final Color DANGER = new Color(0xC0262C);
    private static final Color MUTED = new Color(0x6B7280);
    private static final Color ACCENT = new Color(0x2563EB);

    final JSlider shooterSlider = new JSlider(JSlider.VERTICAL, 0, 5000, 0);
    final JSlider climberSlider = new JSlider(JSlider.VERTICAL, 0, 100, 0);
    final JLabel shooterLabel = new JLabel("RPM: 0", SwingConstants.CENTER);
    final JLabel climberLabel = new JLabel("Extension: 0%", SwingConstants.CENTER);

    final JButton connectButton = new JButton("Connect");
    final JToggleButton enableButton = new JToggleButton("Enable control");
    final JButton stopButton = new JButton("Stop mechanisms");
    final JButton estopButton = new JButton("E-STOP (Esc)");
    final JToggleButton shooterButton = new JToggleButton("Run shooter");
    final JButton extendButton = new JButton("Extend (hold)");
    final JButton retractButton = new JButton("Retract (hold)");
    final JToggleButton keyboardButton = new JToggleButton("Keyboard controller");
    final JSpinner pollRate = new JSpinner(new SpinnerNumberModel(30, 5, 100, 5));
    final JSpinner refreshRate = new JSpinner(new SpinnerNumberModel(10.0, 0.2, 20.0, 1.0));
    final JButton variablesButton = new JButton("All variables...");
    final JButton keymapButton = new JButton("View / edit keys...");
    final JButton reloadButton = new JButton("Reload keys");

    private final JLabel linkLabel = new JLabel("Disconnected");
    private final JLabel noticeLabel = new JLabel(" ");
    private final JLabel messageLabel = new JLabel("Start the robot simulation, then press Connect.");
    private final Map<String, JLabel> readouts = new LinkedHashMap<>();
    private final ControllerView controllerView = new ControllerView();

    private Keymap keymap;
    final RobotLink link;
    private RobotLink.Status status;
    /** Set while the UI is being updated from telemetry, so listeners do not echo it back. */
    private boolean syncing;

    public GUI(Keymap keymap) {
        super("Shooter and Climber");
        this.keymap = keymap;
        this.link = new RobotLink(this, keymap);

        JPanel columns = new JPanel(new GridLayout(1, 3, 8, 8));
        columns.add(buildSliders());
        columns.add(buildTelemetry());
        columns.add(buildController());

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        root.add(buildToolbar(), BorderLayout.NORTH);
        root.add(columns, BorderLayout.CENTER);
        root.add(messageLabel, BorderLayout.SOUTH);
        setContentPane(root);

        wireEvents();
        installKeyboard();
        onStatus(new RobotLink.Status(RobotLink.State.DISCONNECTED, false, false, false, null, Map.of(), Map.of()));

        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                link.shutdown();
                dispose();
                System.exit(0);
            }
        });
        setMinimumSize(new Dimension(900, 600));
        setSize(1000, 660);
        setLocationByPlatform(true);
    }

    // ---------------------------------------------------------------- layout

    private JComponent buildToolbar() {
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        left.add(connectButton);
        left.add(linkLabel);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        right.add(enableButton);
        right.add(stopButton);
        estopButton.setForeground(DANGER);
        estopButton.setFont(estopButton.getFont().deriveFont(Font.BOLD, 14f));
        right.add(estopButton);

        JPanel bar = new JPanel(new BorderLayout(0, 4));
        bar.add(left, BorderLayout.WEST);
        bar.add(right, BorderLayout.EAST);
        noticeLabel.setForeground(WARN);
        bar.add(noticeLabel, BorderLayout.SOUTH);
        return bar;
    }

    private JComponent buildSliders() {
        shooterSlider.setMajorTickSpacing(1000);
        shooterSlider.setMinorTickSpacing(250);
        climberSlider.setMajorTickSpacing(20);
        climberSlider.setMinorTickSpacing(5);
        for (JSlider slider : new JSlider[] {shooterSlider, climberSlider}) {
            slider.setPaintTicks(true);
            slider.setPaintLabels(true);
        }

        JPanel shooterPanel = new JPanel(new BorderLayout(0, 4));
        shooterPanel.add(heading("Shooter"), BorderLayout.NORTH);
        shooterPanel.add(shooterSlider, BorderLayout.CENTER);
        shooterPanel.add(stack(shooterLabel, shooterButton, new JLabel(" ")), BorderLayout.SOUTH);

        JPanel climberPanel = new JPanel(new BorderLayout(0, 4));
        climberPanel.add(heading("Climber"), BorderLayout.NORTH);
        climberPanel.add(climberSlider, BorderLayout.CENTER);
        climberPanel.add(stack(climberLabel, extendButton, retractButton), BorderLayout.SOUTH);

        JPanel sliders = new JPanel(new GridLayout(1, 2, 5, 5));
        sliders.add(shooterPanel);
        sliders.add(climberPanel);
        return boxed(sliders, "Mechanisms");
    }

    private JComponent buildTelemetry() {
        JPanel labels = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = 0;
        c.insets = new Insets(1, 4, 1, 4);

        section(labels, c, "Robot", "robot.enabled", "Enabled", "robot.mode", "Mode",
            "robot.batteryVoltage", "Battery", "robot.inputCurrent", "Input current");
        section(labels, c, "Shooter", "shooter.targetRPM", "Target RPM", "shooter.measuredRPM", "Measured RPM",
            "shooter.running", "Running", "shooter.ready", "Ready");
        section(labels, c, "Climber", "climber.extension", "Extension", "climber.direction", "Direction");
        section(labels, c, "Controller", "controller.connected", "Joystick connected",
            "controller.emulated", "Emulated", "controller.forward", "Forward", "controller.right", "Right");

        c.gridx = 0;
        c.gridwidth = 2;
        c.weighty = 1;
        labels.add(Box.createVerticalGlue(), c);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.CENTER, 6, 0));
        footer.add(new JLabel("Refresh Hz"));
        footer.add(refreshRate);
        footer.add(variablesButton);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(labels, BorderLayout.CENTER);
        panel.add(footer, BorderLayout.SOUTH);
        return boxed(panel, "Telemetry");
    }

    private void section(JPanel panel, GridBagConstraints c, String title, String... keysAndNames) {
        c.gridx = 0;
        c.gridwidth = 2;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        JLabel head = heading(title);
        head.setHorizontalAlignment(SwingConstants.LEFT);
        panel.add(head, c);
        c.gridy++;
        c.gridwidth = 1;
        for (int i = 0; i < keysAndNames.length; i += 2) {
            JLabel name = new JLabel(keysAndNames[i + 1]);
            name.setForeground(MUTED);
            JLabel value = new JLabel("-", SwingConstants.RIGHT);
            readouts.put(keysAndNames[i], value);
            c.gridx = 0;
            panel.add(name, c);
            c.gridx = 1;
            panel.add(value, c);
            c.gridy++;
        }
    }

    private JComponent buildController() {
        JPanel GUIpanel = new JPanel(new BorderLayout(0, 6));
        GUIpanel.setBackground(Color.WHITE);

        JPanel top = new JPanel(new FlowLayout(FlowLayout.CENTER, 6, 4));
        top.setOpaque(false);
        top.add(keyboardButton);
        top.add(new JLabel("Hz"));
        top.add(pollRate);

        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.CENTER, 6, 4));
        bottom.setOpaque(false);
        bottom.add(keymapButton);
        bottom.add(reloadButton);

        GUIpanel.add(top, BorderLayout.NORTH);
        GUIpanel.add(controllerView, BorderLayout.CENTER);
        GUIpanel.add(bottom, BorderLayout.SOUTH);
        return boxed(GUIpanel, "Keyboard controller");
    }

    private static JComponent boxed(JComponent content, String title) {
        content.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createTitledBorder(title), BorderFactory.createEmptyBorder(4, 4, 4, 4)));
        return content;
    }

    private static JLabel heading(String text) {
        JLabel label = new JLabel(text, SwingConstants.CENTER);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        return label;
    }

    private static JPanel stack(JComponent... parts) {
        JPanel panel = new JPanel(new GridLayout(parts.length, 1, 0, 4));
        for (JComponent part : parts) panel.add(part);
        return panel;
    }

    // ---------------------------------------------------------------- events

    private void wireEvents() {
        event e = new event();
        shooterSlider.addChangeListener(e);
        climberSlider.addChangeListener(e);

        connectButton.addActionListener(a -> {
            if (status.state() == RobotLink.State.CONNECTED) link.disconnect();
            else link.connect();
        });
        enableButton.addActionListener(a -> {
            if (enableButton.isSelected()) link.enable();
            else link.disable();
        });
        stopButton.addActionListener(a -> link.stopMechanisms());
        estopButton.addActionListener(a -> link.estop());
        shooterButton.addActionListener(a -> link.setShooterOn(shooterButton.isSelected()));
        holdToRun(extendButton, "EXTEND");
        holdToRun(retractButton, "RETRACT");
        keyboardButton.addActionListener(a -> {
            if (keyboardButton.isSelected()) link.startKeyboard(((Number) pollRate.getValue()).doubleValue());
            else link.stopKeyboard();
        });
        refreshRate.addChangeListener(a -> link.setRefreshRate(((Number) refreshRate.getValue()).doubleValue()));
        variablesButton.addActionListener(a -> link.requestVariables(this::showVariables));
        keymapButton.addActionListener(a -> editKeymap());
        reloadButton.addActionListener(a -> reloadKeymap());
    }

    private void holdToRun(JButton button, String direction) {
        button.getModel().addChangeListener(new ChangeListener() {
            private boolean held;
            @Override public void stateChanged(ChangeEvent e) {
                boolean now = button.getModel().isPressed() && button.isEnabled();
                if (now == held) return;
                held = now;
                link.setClimberDirection(now ? direction : "STOP");
            }
        });
    }

    public class event implements ChangeListener {
        public void stateChanged(ChangeEvent e) {
            if (syncing) return;
            if (e.getSource() == shooterSlider) {
                shooterLabel.setText("RPM: " + shooterSlider.getValue());
                link.setShooterTarget(shooterSlider.getValue());
            } else {
                climberLabel.setText("Extension: " + climberSlider.getValue() + "%");
                // Move only once the user lets go, not for every position dragged through.
                if (!climberSlider.getValueIsAdjusting()) link.moveClimberTo(climberSlider.getValue());
            }
        }
    }

    private void installKeyboard() {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(e -> {
            if (e.getID() == KeyEvent.KEY_RELEASED) link.keyUp(Keymap.names(e));
            if (SwingUtilities.getWindowAncestor(e.getComponent()) != this && e.getComponent() != this) return false;
            if (e.getID() == KeyEvent.KEY_PRESSED && e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                link.estop();
                return true;
            }
            if (status == null || !status.emulating()) return false;
            if (e.getID() == KeyEvent.KEY_PRESSED) link.keyDown(Keymap.names(e));
            // Swallow bound keys so Space does not click a button and arrows do not move a slider.
            if (e.getID() == KeyEvent.KEY_TYPED) return true;
            return keymap.uses(Keymap.names(e));
        });
        // A key released while another window has focus never reaches us, so drop everything.
        addWindowFocusListener(new WindowAdapter() {
            @Override public void windowLostFocus(WindowEvent e) { link.releaseAllKeys(); }
        });
    }

    // ---------------------------------------------------------------- link callbacks

    @Override public void onMessage(String message) { messageLabel.setText(message); }

    @Override public void onStatus(RobotLink.Status s) {
        status = s;
        Map<String, Object> t = s.telemetry();
        boolean connected = s.state() == RobotLink.State.CONNECTED;
        boolean manual = connected && s.enabled() && !s.emulating();

        syncing = true;
        try {
            connectButton.setText(connected ? "Disconnect" : "Connect");
            connectButton.setEnabled(s.state() != RobotLink.State.CONNECTING);
            linkLabel.setText(switch (s.state()) {
                case CONNECTED -> "Connected to " + RobotLink.PIPE_NAME;
                case CONNECTING -> "Connecting...";
                case DISCONNECTED -> "Disconnected";
            });
            linkLabel.setForeground(connected ? OK : MUTED);

            enableButton.setEnabled(connected);
            enableButton.setSelected(s.enabled());
            enableButton.setText(s.enabled() ? "Control ENABLED" : "Enable control");
            stopButton.setEnabled(connected);
            estopButton.setEnabled(connected);

            shooterSlider.setEnabled(connected && !s.emulating());
            shooterButton.setEnabled(manual);
            shooterButton.setSelected(s.shooterOn());
            shooterButton.setText(s.shooterOn() ? "Stop shooter" : "Run shooter");
            climberSlider.setEnabled(manual);
            extendButton.setEnabled(manual);
            retractButton.setEnabled(manual);

            keyboardButton.setEnabled(connected && s.enabled());
            keyboardButton.setSelected(s.emulating());
            pollRate.setEnabled(!s.emulating());
            variablesButton.setEnabled(connected);

            if (!connected) {
                shooterSlider.setValue(0);
                climberSlider.setValue(0);
                shooterLabel.setText("RPM: 0");
                climberLabel.setText("Extension: 0%");
            } else {
                showClimber(s, t);
            }
        } finally {
            syncing = false;
        }

        noticeLabel.setText(notice(s, t));
        readouts.forEach((key, label) -> show(label, key, t.get(key)));
        controllerView.update(s.emulating(), s.controller());
    }

    /** The climber slider shows the real extension unless the user is moving it or a move is running. */
    private void showClimber(RobotLink.Status s, Map<String, Object> t) {
        if (climberSlider.getValueIsAdjusting() || !(t.get("climber.extension") instanceof Number n)) return;
        int actual = (int) Math.round(n.doubleValue());
        if (s.climberTarget() == null) {
            climberSlider.setValue(actual);
            climberLabel.setText("Extension: " + actual + "%");
        } else {
            climberSlider.setValue(s.climberTarget());
            climberLabel.setText("Extension: " + actual + "% \u2192 " + s.climberTarget() + "%");
        }
    }

    private static String notice(RobotLink.Status s, Map<String, Object> t) {
        if (s.emulating()) return "Keyboard controller on: A runs the shooter, B extends, X retracts."
            + (Boolean.FALSE.equals(t.get("robot.enabled")) ? " Enable the robot in the Driver Station first." : "");
        if (s.enabled() && Boolean.FALSE.equals(t.get("robot.enabled")))
            return "The robot is disabled in the Driver Station, so real motors will not move.";
        return " ";
    }

    private static void show(JLabel label, String key, Object value) {
        String text = "-";
        Color color = Color.BLACK;
        if (value instanceof Boolean b) {
            text = b ? "Yes" : "No";
            color = b ? OK : MUTED;
        } else if (value instanceof Number n) {
            double d = Math.abs(n.doubleValue()) < 0.005 ? 0 : n.doubleValue(); // no "-0.00"
            text = switch (key) {
                case "robot.batteryVoltage" -> String.format("%.2f V", d);
                case "robot.inputCurrent" -> String.format("%.2f A", d);
                case "climber.extension" -> String.format("%.1f%%", d);
                case "shooter.targetRPM", "shooter.measuredRPM" -> String.format("%.0f", d);
                default -> String.format("%.2f", d);
            };
        } else if (value != null) {
            text = value.toString();
        }
        label.setText(text);
        label.setForeground(color);
    }

    // ---------------------------------------------------------------- dialogs

    private void showVariables(Map<String, Object> variables) {
        StringBuilder text = new StringBuilder();
        variables.forEach((key, value) -> {
            if (value instanceof Map<?, ?> map) {
                text.append(key).append(":\n");
                map.entrySet().stream()
                    .sorted((a, b) -> a.getKey().toString().compareTo(b.getKey().toString()))
                    .forEach(entry -> text.append("    ").append(entry.getKey()).append(": ").append(entry.getValue()).append('\n'));
            } else {
                text.append(key).append(": ").append(value).append('\n');
            }
        });
        JTextArea area = new JTextArea(text.toString(), 25, 60);
        area.setEditable(false);
        area.setCaretPosition(0);
        JOptionPane.showMessageDialog(this, new JScrollPane(area), "Shared variables", JOptionPane.PLAIN_MESSAGE);
    }

    private void editKeymap() {
        link.releaseAllKeys();
        try {
            JTextArea area = new JTextArea(Files.readString(keymap.file()), 25, 70);
            area.setTabSize(4);
            area.setCaretPosition(0);
            JPanel panel = new JPanel(new BorderLayout(0, 6));
            panel.add(new JLabel(keymap.file().toString()), BorderLayout.NORTH);
            panel.add(new JScrollPane(area), BorderLayout.CENTER);
            Object[] options = {"Save", "Cancel"};
            int choice = JOptionPane.showOptionDialog(this, panel, "Key bindings", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options, options[1]);
            if (choice != 0) return;
            Files.writeString(keymap.file(), area.getText());
            reloadKeymap();
        } catch (IOException error) {
            onMessage("Could not edit key bindings: " + error.getMessage());
        }
    }

    private void reloadKeymap() {
        try {
            keymap = Keymap.load(keymap.file());
            link.setKeymap(keymap);
            link.releaseAllKeys();
            controllerView.repaint();
            onMessage("Reloaded " + keymap.file());
        } catch (IOException error) {
            onMessage("Could not reload key bindings: " + error.getMessage());
        }
    }

    // ---------------------------------------------------------------- controller drawing

    /** Draws the emulated controller, with the bound key on each control. */
    private final class ControllerView extends JComponent {
        private boolean active;
        private Map<String, Object> values = Map.of();

        ControllerView() {
            setPreferredSize(new Dimension(280, 330));
        }

        void update(boolean active, Map<String, Object> values) {
            this.active = active;
            this.values = values;
            repaint();
        }

        private boolean on(String key) { return Boolean.TRUE.equals(values.get(key)); }
        private double value(String key) { return values.get(key) instanceof Number n ? n.doubleValue() : 0; }
        private String bound(String control) { return keymap.get("buttons", control); }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setFont(getFont() != null ? getFont().deriveFont(11f) : new Font(Font.SANS_SERIF, Font.PLAIN, 11));

            double scale = Math.min(getWidth() / 280.0, getHeight() / 330.0);
            g.translate((getWidth() - 280 * scale) / 2, (getHeight() - 330 * scale) / 2);
            g.scale(scale, scale);

            pill(g, 10, 6, 125, "LT  " + bound("left_trigger"), value("controller_left_trigger") > 0.5);
            pill(g, 145, 6, 125, "RT  " + bound("right_trigger"), value("controller_right_trigger") > 0.5);
            pill(g, 10, 34, 125, "LB  " + bound("left_bumper"), on("controller_lb"));
            pill(g, 145, 34, 125, "RB  " + bound("right_bumper"), on("controller_rb"));
            pill(g, 10, 62, 125, "Back  " + bound("back"), on("controller_back"));
            pill(g, 145, 62, 125, "Start  " + bound("start"), on("controller_start"));

            stick(g, 72, 138, "left_stick", "controller_left_x", "controller_left_y", on("controller_ls"));
            stick(g, 208, 138, "right_stick", "controller_right_x", "controller_right_y", on("controller_rs"));

            int dpad = active ? (int) value("controller_dpad") : -1;
            pad(g, 72, 260, "\u2191", dpad == 315 || dpad == 0 || dpad == 45, 0, -32);
            pad(g, 72, 260, "\u2192", dpad >= 45 && dpad <= 135, 32, 0);
            pad(g, 72, 260, "\u2193", dpad >= 135 && dpad <= 225, 0, 32);
            pad(g, 72, 260, "\u2190", dpad >= 225 && dpad <= 315, -32, 0);

            face(g, 208, 228, "Y", bound("y"), on("controller_y"));
            face(g, 240, 260, "B", bound("b"), on("controller_b"));
            face(g, 208, 292, "A", bound("a"), on("controller_a"));
            face(g, 176, 260, "X", bound("x"), on("controller_x"));
            g.dispose();
        }

        private void fill(Graphics2D g, Shape shape, boolean lit) {
            g.setColor(lit ? ACCENT : new Color(0xF1F3F5));
            g.fill(shape);
            g.setColor(lit ? ACCENT.darker() : new Color(0xC9CED6));
            g.draw(shape);
        }

        private void text(Graphics2D g, String s, double cx, double cy, Color color) {
            FontMetrics m = g.getFontMetrics();
            g.setColor(color);
            g.drawString(s, (float) (cx - m.stringWidth(s) / 2.0), (float) (cy + (m.getAscent() - m.getDescent()) / 2.0));
        }

        private Color ink(boolean lit) { return lit ? Color.WHITE : active ? Color.BLACK : MUTED; }

        private void pill(Graphics2D g, int x, int y, int w, String label, boolean lit) {
            fill(g, new java.awt.geom.RoundRectangle2D.Double(x, y, w, 22, 22, 22), lit);
            text(g, label, x + w / 2.0, y + 11, ink(lit));
        }

        private void stick(Graphics2D g, int cx, int cy, String group, String xKey, String yKey, boolean clicked) {
            fill(g, new java.awt.geom.Ellipse2D.Double(cx - 34, cy - 34, 68, 68), false);
            double x = cx + value(xKey) * 22;
            double y = cy + value(yKey) * 22;
            fill(g, new java.awt.geom.Ellipse2D.Double(x - 12, y - 12, 24, 24), clicked || value(xKey) != 0 || value(yKey) != 0);
            String keys = keymap.get(group, "y_negative") + " " + keymap.get(group, "x_negative") + " "
                + keymap.get(group, "y_positive") + " " + keymap.get(group, "x_positive");
            text(g, keys, cx, cy + 45, MUTED);
            text(g, "click: " + bound(group), cx, cy + 58, MUTED);
        }

        private void pad(Graphics2D g, int cx, int cy, String arrow, boolean lit, int dx, int dy) {
            fill(g, new java.awt.geom.RoundRectangle2D.Double(cx + dx - 16, cy + dy - 16, 32, 32, 8, 8), lit);
            text(g, arrow, cx + dx, cy + dy, ink(lit));
        }

        private void face(Graphics2D g, int cx, int cy, String name, String key, boolean lit) {
            fill(g, new java.awt.geom.Ellipse2D.Double(cx - 19, cy - 19, 38, 38), lit);
            text(g, name, cx, cy - 6, ink(lit));
            text(g, key.length() > 5 ? key.substring(0, 5) : key, cx, cy + 8, lit ? Color.WHITE : MUTED);
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (ReflectiveOperationException | UnsupportedLookAndFeelException ignored) {
                // The default look and feel works too.
            }
            try {
                new GUI(Keymap.load(Keymap.locate())).setVisible(true);
            } catch (IOException error) {
                JOptionPane.showMessageDialog(null, "Could not read the key bindings:\n" + error.getMessage(),
                    "Shooter and Climber", JOptionPane.ERROR_MESSAGE);
            }
        });
    }
}
