package com.approok.core.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Prints the AppRook mark and runtime identity to the console. */
public class StartupBanner {

  private static final int COMPACT_DETAILS_WIDTH = 48;
  private static final int LARGE_FRAME_WIDTH = 58;
  private static final Pattern ANSI_PATTERN = Pattern.compile("\u001B\\[[0-9;]*m");

  private static final List<String> COMPACT_ROOK = List.of(
      "███  ██  ███", "███  ██  ███", "████████████", "▀██████████▀", " ▀████████▀ ",
      "   ██████   ", "   ██████   ", " ▄████████▄ ", " ██████████ ");
  private static final List<String> COMPACT_WORDMARK = List.of(
      " ▄▄▄  ████▄ ████▄ ████▄  ▄▄▄   ▄▄▄  ██ ██",
      "██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ██",
      "██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ████ ",
      "█████ ████▀ ████▀ ████▀ ██ ██ ██ ██ ████ ",
      "██ ██ ██    ██    ██ ██ ██ ██ ██ ██ ██ ██",
      "██ ██ ██    ██    ██  █  ▀▀▀   ▀▀▀  ██  █");
  private static final List<String> LARGE_ROOK = List.of(
      "██ ██ ██", "████████", " ██████ ", "  ████  ", " ██████ ", "████████");
  private static final List<String> LARGE_WORDMARK = List.of(
      " ███  ████  ████  ████   ███   ███  ██ ██",
      "██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ██",
      "██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ██ ████ ",
      "█████ ████  ████  ████  ██ ██ ██ ██ ███  ",
      "██ ██ ██    ██    ██ ██ ██ ██ ██ ██ ██ ██",
      "██ ██ ██    ██    ██  █  ███   ███  ██  █");

  private StartupBanner() {}

  /**
   * Prints the startup banner. Set {@code approok.banner.style} to {@code compact},
   * {@code block}, or {@code ascii}. The default {@code compact} style shows a poppy-red
   * rook beside the block wordmark, with two lines of runtime details below the name.
   * The wordmark uses the console's foreground color. The {@code ascii} mode
   * produces three uncolored log lines.
   *
   * <p>{@code approok.banner.color}, {@code approok.banner.unicode} and
   * {@code approok.banner.truecolor} default to {@code true}. The {@code wilabs.banner.*}
   * properties still work when their corresponding AppRook property is absent.
   * The former {@code neo} style selects the compact layout.
   *
   * @param info runtime identity to display
   */
  public static void print(Info info) {
    String style = property("style", "compact").strip().toLowerCase(Locale.ROOT);
    boolean color = Boolean.parseBoolean(property("color", "true"));
    boolean unicode = Boolean.parseBoolean(property("unicode", "true"));
    boolean trueColor = Boolean.parseBoolean(property("truecolor", "true"));

    render(Objects.requireNonNull(info, "info"), style, color, unicode, trueColor).forEach(System.out::println);
    System.out.flush();
  }

  private static String property(String suffix, String defaultValue) {
    String value = System.getProperty("approok.banner." + suffix);
    return value == null ? System.getProperty("wilabs.banner." + suffix, defaultValue) : value;
  }

  static List<String> render(Info info, String style, boolean color, boolean unicode, boolean trueColor) {
    var theme = new Theme(color, trueColor);
    return switch (style) {
      case "ascii" -> List.of("[ AppRook " + info.version + " ]",
          "cluster=" + info.clusterName + "   service=" + info.serviceName, "nodeId=" + info.id);
      case "block" -> {
        var frame = unicode ? Frame.block() : Frame.ascii();
        yield frame.wrap(block(info, theme, frame, unicode));
      }
      default -> {
        var frame = unicode ? Frame.compact() : Frame.ascii();
        yield frame.wrap(compact(info, theme, frame, unicode));
      }
    };
  }

  private static List<String> compact(Info info, Theme theme, Frame frame, boolean unicode) {
    String separator = theme.muted(unicode ? "  ·  " : "  |  ");
    var details = List.of(theme.muted("version") + " " + info.version + separator
            + theme.muted("cluster") + " " + info.clusterName + separator
            + theme.muted("service") + " " + info.serviceName,
        theme.muted("nodeId") + "  " + info.id);

    var right = new ArrayList<String>(COMPACT_ROOK.size());
    for (String row : COMPACT_WORDMARK) {
      right.add(graphic(row, unicode));
    }
    right.add(theme.muted(frame.rule.repeat(Math.max(COMPACT_DETAILS_WIDTH, width(details)))));
    right.addAll(details);

    var lines = new ArrayList<String>(COMPACT_ROOK.size() + 2);
    lines.add("");
    for (int i = 0; i < COMPACT_ROOK.size(); i++) {
      lines.add(" " + theme.accent(graphic(COMPACT_ROOK.get(i), unicode)) + "   " + right.get(i));
    }
    lines.add("");
    return lines;
  }

  private static List<String> block(Info info, Theme theme, Frame frame, boolean unicode) {
    var lines = new ArrayList<String>();
    lines.add("");
    for (int i = 0; i < LARGE_ROOK.size(); i++) {
      lines.add("  " + theme.accent(graphic(LARGE_ROOK.get(i), unicode)) + "    "
          + graphic(LARGE_WORDMARK.get(i), unicode));
    }
    var meta = metadata(info, theme);
    String version = field("version", info.version, theme);
    int dividerWidth = Math.max(LARGE_FRAME_WIDTH, 1 + Math.max(width(meta), visibleLength(version))) - 2;
    lines.add(" " + theme.muted(frame.rule.repeat(dividerWidth)) + " ");
    lines.add(" " + version);
    for (String row : meta) {
      lines.add(" " + row);
    }
    return lines;
  }

  private static List<String> metadata(Info info, Theme theme) {
    return List.of(field("cluster", info.clusterName, theme), field("service", info.serviceName, theme),
        field("nodeId", info.id, theme));
  }

  private static String field(String label, String value, Theme theme) {
    return theme.muted(label) + " ".repeat(9 - label.length()) + value;
  }

  private static String graphic(String text, boolean unicode) {
    return unicode ? text : text.replace('▄', '#').replace('▀', '#').replace('█', '#');
  }

  private static int width(List<String> lines) {
    return lines.stream().mapToInt(StartupBanner::visibleLength).max().orElse(0);
  }

  private static int visibleLength(String text) {
    return ANSI_PATTERN.matcher(text).replaceAll("").length();
  }

  /**
   * The cluster, application, node and version fields displayed during startup.
   * @param clusterName cluster name
   * @param serviceName application name
   * @param id node identifier
   * @param version AppRook version
   */
  public record Info(String clusterName, String serviceName, String id, String version) {
    /**
     * Creates banner metadata, using a dash for an unavailable value.
     * @param clusterName cluster name
     * @param serviceName application name
     * @param id node identifier
     * @param version AppRook version
     * @return metadata ready to display
     */
    public static Info of(String clusterName, String serviceName, String id, String version) {
      return new Info(Objects.toString(clusterName, "-"), Objects.toString(serviceName, "-"),
          Objects.toString(id, "-"), Objects.toString(version, "-"));
    }
  }

  /**
   * Supplies the characters and colors used to render the startup banner.
   */
  private record Theme(boolean color, boolean trueColor) {
    private String accent(String text) {
      // AppRook UI brand color #CB3930, with ANSI red for basic terminals.
      return paint(trueColor ? "38;2;203;57;48" : "31", text);
    }

    private String muted(String text) {
      return paint("2", text);
    }

    private String paint(String code, String text) {
      return color ? "\u001B[" + code + "m" + text + "\u001B[0m" : text;
    }
  }

  /**
   * Holds the rendered pieces of one banner frame.
   */
  private record Frame(String topLeft, String topRight, String bottomLeft, String bottomRight,
                       String horizontal, String vertical, String rule) {
    private static Frame compact() {
      return new Frame("╭", "╮", "╰", "╯", "─", "│", "─");
    }

    private static Frame block() {
      return new Frame("╔", "╗", "╚", "╝", "═", "║", "─");
    }

    private static Frame ascii() {
      return new Frame("+", "+", "+", "+", "-", "|", "-");
    }

    private List<String> wrap(List<String> rows) {
      int width = width(rows);
      String border = horizontal.repeat(width + 2);
      var lines = new ArrayList<String>(rows.size() + 2);
      lines.add(topLeft + border + topRight);
      for (String row : rows) {
        lines.add(vertical + " " + row + " ".repeat(width - visibleLength(row) + 1) + vertical);
      }
      lines.add(bottomLeft + border + bottomRight);
      return lines;
    }
  }
}
