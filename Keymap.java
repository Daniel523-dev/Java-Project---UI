import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keyboard bindings, read from and written to the same controller_keys.txt
 * format that test_control.py uses, so both tools can share one file.
 */
public final class Keymap {
    private record Section(String title, String group, String description, String[] keys, String[] defaults) {}

    private static final Section[] SECTIONS = {
        new Section("Left Stick", "left_stick",
            "Move the left analog stick. No mechanism actions are bound to its axes.",
            new String[] {"x_negative", "x_positive", "y_negative", "y_positive"},
            new String[] {"a", "d", "w", "s"}),
        new Section("Right Stick", "right_stick",
            "Move the right analog stick. No mechanism actions are bound to its axes.",
            new String[] {"x_negative", "x_positive", "y_negative", "y_positive"},
            new String[] {"j", "l", "i", "k"}),
        new Section("D-Pad", "dpad",
            "Set the directional pad direction. No mechanism actions are bound to it.",
            new String[] {"up", "right", "down", "left"},
            new String[] {"up", "right", "down", "left"}),
        new Section("Buttons", "buttons",
            "A: run shooter. B: extend climber. X: retract climber. Y, bumpers, triggers, Back, Start, and stick clicks have no command binding.",
            new String[] {"a", "b", "x", "y", "left_bumper", "right_bumper", "left_trigger", "right_trigger", "back", "start", "left_stick", "right_stick"},
            new String[] {"space", "e", "q", "r", "1", "3", "z", "c", "backspace", "enter", "f", "g"}),
    };

    private final Path file;
    private final Map<String, Map<String, String>> groups = new LinkedHashMap<>();

    private Keymap(Path file) {
        this.file = file;
        for (Section s : SECTIONS) {
            Map<String, String> map = new LinkedHashMap<>();
            for (int i = 0; i < s.keys().length; i++) map.put(s.keys()[i], s.defaults()[i]);
            groups.put(s.group(), map);
        }
    }

    public Path file() { return file; }

    /** The key name bound to one control, such as get("buttons", "a"). */
    public String get(String group, String control) { return groups.get(group).get(control); }

    /** True if any control is bound to one of these key names. */
    public boolean uses(Set<String> names) {
        return groups.values().stream().anyMatch(m -> m.values().stream().anyMatch(names::contains));
    }

    /**
     * Uses -Dkeymap=path if given, then ./controller_keys.txt, then the file beside
     * test_control.py in a sibling folder.
     */
    public static Path locate() {
        String override = System.getProperty("keymap");
        if (override != null) return Path.of(override);
        Path local = Path.of("controller_keys.txt").toAbsolutePath();
        if (Files.exists(local)) return local;
        Path parent = local.getParent().getParent();
        if (parent != null) {
            try (DirectoryStream<Path> siblings = Files.newDirectoryStream(parent, Files::isDirectory)) {
                for (Path dir : siblings) {
                    if (Files.exists(dir.resolve("test_control.py"))) return dir.resolve("controller_keys.txt");
                }
            } catch (IOException ignored) {
                // Fall through to the local file.
            }
        }
        return local;
    }

    /** Loads the file, keeping defaults for bad sections, then rewrites it in canonical form. */
    public static Keymap load(Path file) throws IOException {
        Keymap map = new Keymap(file);
        if (Files.exists(file)) map.parse(Files.readAllLines(file, StandardCharsets.UTF_8));
        Files.writeString(file, map.format(), StandardCharsets.UTF_8);
        return map;
    }

    private static String squash(String s) { return s.toLowerCase().replace(" ", "").replace("-", "").replace("_", ""); }

    private void parse(List<String> lines) {
        Map<String, String> titles = new HashMap<>();
        for (Section s : SECTIONS) titles.put(squash(s.title()), s.group());

        Map<String, Map<String, String>> found = new HashMap<>();
        Set<String> invalid = new HashSet<>();
        Set<String> headed = new HashSet<>();
        String current = null;

        for (String line : lines) {
            String s = line.strip();
            if (s.isEmpty() || s.startsWith("#")) continue;
            if (s.endsWith(":") && !s.substring(0, s.length() - 1).contains(": ") && !s.equalsIgnoreCase("key binds:")) {
                current = titles.get(squash(s.substring(0, s.length() - 1)));
                if (current == null) continue;
                if (found.containsKey(current)) invalid.add(current);
                found.putIfAbsent(current, new HashMap<>());
                continue;
            }
            if (current == null) continue;
            if (s.equalsIgnoreCase("key binds:")) {
                if (!headed.add(current)) invalid.add(current);
                continue;
            }
            int split = s.indexOf(": ");
            if (split < 0) {
                invalid.add(current);
                continue;
            }
            String key = canonicalControl(current, s.substring(0, split).strip());
            String value = s.substring(split + 2).strip().toLowerCase();
            if (key.isEmpty() || value.isEmpty() || found.get(current).containsKey(key)) {
                invalid.add(current);
                continue;
            }
            found.get(current).put(key, value);
        }

        for (Section s : SECTIONS) {
            Map<String, String> section = found.get(s.group());
            if (section == null || invalid.contains(s.group()) || !headed.contains(s.group())) continue;
            if (!section.keySet().equals(Set.of(s.keys()))) continue;
            for (String key : s.keys()) groups.get(s.group()).put(key, section.get(key));
        }
    }

    private String canonicalControl(String group, String raw) {
        for (String known : groups.get(group).keySet()) {
            if (squash(known).equals(squash(raw))) return known;
        }
        return raw.toLowerCase();
    }

    private String format() {
        List<String> out = new ArrayList<>();
        for (Section s : SECTIONS) {
            out.add(s.title() + ":");
            out.add("\t# " + s.description());
            out.add("\tKey binds:");
            for (String key : s.keys()) out.add("\t\t" + key + ": " + get(s.group(), key));
            out.add("");
        }
        return String.join(System.lineSeparator(), out).stripTrailing() + System.lineSeparator();
    }

    /** Translates a Swing key event into the names the Python "keyboard" package uses. */
    public static Set<String> names(KeyEvent e) {
        int code = e.getKeyCode();
        if (code >= KeyEvent.VK_A && code <= KeyEvent.VK_Z) return Set.of(String.valueOf((char) ('a' + code - KeyEvent.VK_A)));
        if (code >= KeyEvent.VK_0 && code <= KeyEvent.VK_9) return Set.of(String.valueOf(code - KeyEvent.VK_0));
        if (code >= KeyEvent.VK_NUMPAD0 && code <= KeyEvent.VK_NUMPAD9) return Set.of(String.valueOf(code - KeyEvent.VK_NUMPAD0));
        if (code >= KeyEvent.VK_F1 && code <= KeyEvent.VK_F12) return Set.of("f" + (code - KeyEvent.VK_F1 + 1));
        String side = e.getKeyLocation() == KeyEvent.KEY_LOCATION_RIGHT ? "right " : "left ";
        return switch (code) {
            case KeyEvent.VK_SPACE -> Set.of("space");
            case KeyEvent.VK_ENTER -> Set.of("enter");
            case KeyEvent.VK_BACK_SPACE -> Set.of("backspace");
            case KeyEvent.VK_TAB -> Set.of("tab");
            case KeyEvent.VK_UP, KeyEvent.VK_KP_UP -> Set.of("up");
            case KeyEvent.VK_DOWN, KeyEvent.VK_KP_DOWN -> Set.of("down");
            case KeyEvent.VK_LEFT, KeyEvent.VK_KP_LEFT -> Set.of("left");
            case KeyEvent.VK_RIGHT, KeyEvent.VK_KP_RIGHT -> Set.of("right");
            case KeyEvent.VK_SHIFT -> Set.of("shift", side + "shift");
            case KeyEvent.VK_CONTROL -> Set.of("ctrl", side + "ctrl");
            case KeyEvent.VK_ALT -> Set.of("alt", side + "alt");
            case KeyEvent.VK_CAPS_LOCK -> Set.of("caps lock");
            case KeyEvent.VK_INSERT -> Set.of("insert");
            case KeyEvent.VK_DELETE -> Set.of("delete");
            case KeyEvent.VK_HOME -> Set.of("home");
            case KeyEvent.VK_END -> Set.of("end");
            case KeyEvent.VK_PAGE_UP -> Set.of("page up");
            case KeyEvent.VK_PAGE_DOWN -> Set.of("page down");
            case KeyEvent.VK_MINUS -> Set.of("-");
            case KeyEvent.VK_EQUALS -> Set.of("=");
            case KeyEvent.VK_OPEN_BRACKET -> Set.of("[");
            case KeyEvent.VK_CLOSE_BRACKET -> Set.of("]");
            case KeyEvent.VK_SEMICOLON -> Set.of(";");
            case KeyEvent.VK_QUOTE -> Set.of("'");
            case KeyEvent.VK_COMMA -> Set.of(",");
            case KeyEvent.VK_PERIOD -> Set.of(".");
            case KeyEvent.VK_SLASH -> Set.of("/");
            case KeyEvent.VK_BACK_SLASH -> Set.of("\\");
            case KeyEvent.VK_BACK_QUOTE -> Set.of("`");
            default -> Set.of();
        };
    }
}
