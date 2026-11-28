package com.team10014.overthrow;

import com.team10014.overthrow.TelemetryModel.CheckResult;
import com.team10014.overthrow.TelemetryModel.ConnectionMode;
import com.team10014.overthrow.TelemetryModel.LinkState;
import com.team10014.overthrow.TelemetryModel.Level;
import com.team10014.overthrow.TelemetryModel.LogEntry;
import com.team10014.overthrow.TelemetryModel.Scenario;
import com.team10014.overthrow.TelemetryModel.Status;
import com.team10014.overthrow.TelemetryModel.TuningParam;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFormattedTextField;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTextPane;
import javax.swing.JToggleButton;
import javax.swing.Scrollable;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.UIManager;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.border.MatteBorder;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.basic.BasicTabbedPaneUI;
import javax.swing.plaf.metal.DefaultMetalTheme;
import javax.swing.plaf.metal.MetalLookAndFeel;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.Style;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;

/**
 * Main Overthrow window: header, [PRE-MATCH], [TUNING] and [BLACKBOX] tabs.
 * Pure view/controller - every piece of robot state comes from {@link TelemetryModel}.
 */
public final class OverthrowFrame extends JFrame implements TelemetryModel.Listener {

    // ------------------------------------------------------------------ "Tactical Pit Ops" palette

    static final Color BG = new Color(0x121417);
    static final Color HEADER_BG = new Color(0x0C0E11);
    static final Color CARD = new Color(0x1E2229);
    static final Color CARD_HI = new Color(0x2A303A);
    static final Color LINE = new Color(0x313844);
    static final Color TEXT = new Color(0xE7EDF3);
    static final Color MUTED = new Color(0x8C97A6);
    static final Color DIM = new Color(0x5E6878);
    static final Color GREEN = new Color(0x10B981);
    static final Color GREEN_HI = new Color(0x34D399);
    static final Color RED = new Color(0xDC2F45);
    static final Color RED_HI = new Color(0xFF6B7A);
    static final Color AMBER = new Color(0xF59E0B);
    static final Color CYAN = new Color(0x38BDF8);
    static final Color TERMINAL = new Color(0x0A0C0F);

    private static final String MONO = pickFamily(Font.MONOSPACED, "JetBrains Mono", "Cascadia Mono", "Consolas", "Menlo", "DejaVu Sans Mono");
    private static final String SANS = pickFamily(Font.SANS_SERIF, "Segoe UI", "Helvetica Neue", "DejaVu Sans");
    private static final Map<String, Font> FONT_CACHE = new HashMap<>();
    private static final DateTimeFormatter HMS = DateTimeFormatter.ofPattern("HH:mm:ss");

    // ------------------------------------------------------------------ fields

    private final TelemetryModel model;
    private final JTabbedPane tabs = new JTabbedPane();
    private final String[] tabTitleCache = new String[3];

    private final PillLabel badge = new PillLabel("", AMBER, false, true);
    private final JComboBox<Scenario> scenarioBox = new JComboBox<>(Scenario.values());

    private final Banner banner = new Banner();
    private final Map<String, StatusCard> cards = new LinkedHashMap<>();
    private final Sparkline sparkline;
    private final JComboBox<String> autoBox = new JComboBox<>(TelemetryModel.AUTO_ROUTINES.toArray(new String[0]));
    private boolean updatingAutoBox;

    private final MasterSwitch masterSwitch = new MasterSwitch();
    private final List<ParamRow> paramRows = new ArrayList<>();
    private final TacticalButton pushBtn = new TacticalButton("PUSH TO ROBOT", GREEN, new Color(0x03140D));
    private final TacticalButton resetBtn = new TacticalButton("RESET DEFAULTS", CARD_HI, TEXT);
    private final JLabel tuneStatus = new JLabel("No values pushed this session");
    private String lastPushStatus = "No values pushed this session";
    private final JComboBox<ConnectionMode> modeBox = new JComboBox<>(ConnectionMode.values());
    private final TacticalButton runBtn = new TacticalButton("RE-RUN", CARD_HI, TEXT);
    private boolean updatingModeBox;

    private final JTextPane logPane = new JTextPane();
    private JScrollPane logScroll;
    private final FilterChip allChip = new FilterChip("ALL", TEXT);
    private final FilterChip critChip = new FilterChip("CRITICAL", RED_HI);
    private final FilterChip warnChip = new FilterChip("WARNINGS", AMBER);
    private Level logFilter;
    private int unreadCritical;

    // ------------------------------------------------------------------ construction

    public OverthrowFrame(TelemetryModel model) {
        super("Overthrow // Team 10014 \u2014 Pit Ops Console");
        this.model = model;
        this.sparkline = new Sparkline(model);

        setDefaultCloseOperation(EXIT_ON_CLOSE);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                model.stop(); // publishes Armed=false so the robot re-locks tuning immediately
            }
        });
        setIconImage(iconImage());

        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(BG);
        root.add(buildHeader(), BorderLayout.NORTH);

        tabs.setUI(new TacticalTabsUI());
        tabs.setBackground(HEADER_BG);
        tabs.setForeground(TEXT);
        tabs.setFont(mono(Font.BOLD, 14));
        tabs.setFocusable(false);
        tabs.setBorder(BorderFactory.createEmptyBorder());
        tabs.addTab("[PRE-MATCH]", buildPreMatch());
        tabs.addTab("[TUNING]", buildTuning());
        tabs.addTab("[BLACKBOX]", buildBlackbox());
        tabs.addChangeListener(e -> {
            if (tabs.getSelectedIndex() == 2) unreadCritical = 0;
            refreshTabTitles();
        });
        root.add(tabs, BorderLayout.CENTER);
        setContentPane(root);

        setMinimumSize(new Dimension(1300, 780));
        setSize(1440, 900);
        setLocationRelativeTo(null);

        model.addListener(this);
        renderLog();
        applyTuningEnabled();
        telemetryUpdated();
    }

    private JComponent buildHeader() {
        JPanel h = new JPanel(new BorderLayout(20, 0));
        h.setBackground(HEADER_BG);
        h.setBorder(new EmptyBorder(12, 18, 12, 20));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 14, 0));
        left.setOpaque(false);
        JPanel titles = vbox();
        JLabel title = label("<html>OVERTHROW <font color='" + hex(RED) + "'>//</font> TEAM 10014</html>", mono(Font.BOLD, 21), TEXT);
        JLabel sub = label("REBELLION  \u00B7  PIT OPS CONSOLE  \u00B7  v0.2 NT4", mono(Font.PLAIN, 11), MUTED);
        titles.add(title);
        titles.add(Box.createVerticalStrut(3));
        titles.add(sub);
        badge.setToolTipText("NetworkTables connection status");
        left.add(new JLabel(new LogoIcon(42)));
        left.add(titles);
        left.add(Box.createHorizontalStrut(6));
        left.add(badge);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        right.setOpaque(false);
        styleCombo(modeBox);
        modeBox.setPreferredSize(new Dimension(250, 34));
        modeBox.setSelectedItem(model.getConnectionMode());
        modeBox.setToolTipText("Real Robot = team 10014 over NT4  ·  Simulation = 127.0.0.1  ·  Offline Demo = simulated faults");
        modeBox.addActionListener(e -> {
            if (!updatingModeBox) model.setConnectionMode((ConnectionMode) modeBox.getSelectedItem());
        });
        styleCombo(scenarioBox);
        scenarioBox.setPreferredSize(new Dimension(220, 34));
        scenarioBox.addActionListener(e -> model.applyScenario((Scenario) scenarioBox.getSelectedItem()));
        runBtn.setToolTipText("Inject the selected scenario again");
        runBtn.addActionListener(e -> model.applyScenario((Scenario) scenarioBox.getSelectedItem()));
        modeBox.setPreferredSize(new Dimension(240, 32));
        scenarioBox.setPreferredSize(new Dimension(210, 32));
        right.add(labeled("CONNECTION", modeBox));
        right.add(labeled("DEMO SCENARIO", scenarioBox));
        right.add(labeled(" ", runBtn));

        // vertically center both sides
        JPanel l = centered(left);
        JPanel r = centered(right);
        h.add(l, BorderLayout.WEST);
        h.add(r, BorderLayout.EAST);
        return h;
    }

    // ------------------------------------------------------------------ [PRE-MATCH]

    private JComponent buildPreMatch() {
        JPanel p = page(new BorderLayout(0, 18));
        p.add(banner, BorderLayout.NORTH);

        JPanel grid = new JPanel(new GridLayout(2, 3, 16, 16));
        grid.setOpaque(false);
        for (CheckResult c : model.getChecks()) {
            StatusCard card = new StatusCard(c);
            cards.put(c.id(), card);
            grid.add(card);
        }
        cards.get("battery").setExtra(sparkline);

        styleCombo(autoBox);
        autoBox.setSelectedItem(model.getAutoRoutine());
        autoBox.addActionListener(e -> {
            if (!updatingAutoBox) model.setAutoRoutine((String) autoBox.getSelectedItem());
        });
        cards.get("auto").setExtra(autoBox);
        p.add(grid, BorderLayout.CENTER);

        p.add(label("LIVE @ 5 Hz  \u00B7  Card footers show the NetworkTables topic published by frc.robot.overthrow.OverthrowDiagnostics",
                mono(Font.PLAIN, 11), DIM), BorderLayout.SOUTH);
        return p;
    }

    // ------------------------------------------------------------------ [TUNING]

    private JComponent buildTuning() {
        JPanel p = page(new BorderLayout(0, 14));

        JPanel top = vbox();
        masterSwitch.setAlignmentX(Component.LEFT_ALIGNMENT);
        masterSwitch.setMaximumSize(new Dimension(Integer.MAX_VALUE, 96));
        masterSwitch.addActionListener(e -> {
            model.setTuningEnabled(masterSwitch.isSelected());
            applyTuningEnabled();
        });
        top.add(masterSwitch);
        top.add(Box.createVerticalStrut(12));

        RoundedPanel bar = new RoundedPanel(new FlowLayout(FlowLayout.LEFT, 10, 8), CARD, LINE);
        bar.setAlignmentX(Component.LEFT_ALIGNMENT);
        bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 58));
        pushBtn.addActionListener(e -> pushToRobot());
        resetBtn.addActionListener(e -> resetDefaults());
        tuneStatus.setFont(mono(Font.PLAIN, 12));
        tuneStatus.setForeground(MUTED);
        tuneStatus.setBorder(new EmptyBorder(0, 10, 0, 0));
        bar.add(pushBtn);
        bar.add(resetBtn);
        bar.add(tuneStatus);
        top.add(bar);
        p.add(top, BorderLayout.NORTH);

        TrackWidthPanel groups = new TrackWidthPanel();
        groups.setLayout(new BoxLayout(groups, BoxLayout.Y_AXIS));
        groups.setBackground(BG);
        Map<String, RoundedPanel> byGroup = new LinkedHashMap<>();
        for (TuningParam tp : TelemetryModel.TUNING_PARAMS) {
            RoundedPanel g = byGroup.computeIfAbsent(tp.group(), name -> {
                RoundedPanel gp = new RoundedPanel(null, CARD, LINE);
                gp.setLayout(new BoxLayout(gp, BoxLayout.Y_AXIS));
                gp.setBorder(new EmptyBorder(14, 18, 8, 18));
                gp.setAlignmentX(Component.LEFT_ALIGNMENT);
                JLabel hd = label(name.toUpperCase(Locale.ROOT), mono(Font.BOLD, 13), TEXT);
                hd.setBorder(new EmptyBorder(0, 0, 10, 0));
                gp.add(hd);
                groups.add(gp);
                groups.add(Box.createVerticalStrut(12));
                return gp;
            });
            ParamRow row = new ParamRow(tp);
            paramRows.add(row);
            g.add(row);
        }
        for (RoundedPanel g : byGroup.values()) g.setMaximumSize(new Dimension(Integer.MAX_VALUE, g.getPreferredSize().height));
        groups.add(Box.createVerticalGlue());

        JScrollPane sp = new JScrollPane(groups);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.getViewport().setBackground(BG);
        sp.getVerticalScrollBar().setUnitIncrement(18);
        p.add(sp, BorderLayout.CENTER);
        return p;
    }

    private void applyTuningEnabled() {
        boolean on = model.isTuningEnabled();
        masterSwitch.setSelected(on);
        for (ParamRow r : paramRows) r.setLocked(!on);
        updateTuningSummary();
        refreshTabTitles();
    }

    private void updateTuningSummary() {
        long pending = paramRows.stream().filter(ParamRow::dirty).count();
        String blocked = model.getTuningBlockReason();
        pushBtn.setText(pending > 0 ? "PUSH TO ROBOT (" + pending + ")" : "PUSH TO ROBOT");
        pushBtn.setEnabled(blocked == null && pending > 0);
        resetBtn.setEnabled(blocked == null);
        String status = blocked == null || !model.isTuningEnabled() ? lastPushStatus : html(AMBER, blocked.toUpperCase(Locale.ROOT));
        if (!status.equals(tuneStatus.getText())) tuneStatus.setText(status);
    }

    private void pushToRobot() {
        Map<TuningParam, Double> staged = new LinkedHashMap<>();
        for (ParamRow r : paramRows) staged.put(r.p, r.staged());
        int n = model.pushTuning(staged);
        for (ParamRow r : paramRows) r.setValue(r.staged());
        lastPushStatus = n > 0
                ? html(GREEN_HI, String.format("SENT %d VALUE%s %s \u00B7  %s", n, n > 1 ? "S" : "",
                        model.isDemo() ? "(DEMO)" : "OVER NT4", LocalTime.now().format(HMS)))
                : "Nothing to push \u2014 robot already has these values";
        updateTuningSummary();
    }

    private void resetDefaults() {
        int n = model.resetTuningDefaults();
        for (ParamRow r : paramRows) r.setValue(model.getRobotValue(r.p));
        lastPushStatus = html(AMBER, String.format("DEFAULTS SENT  \u00B7  %d value%s changed  \u00B7  %s",
                n, n == 1 ? "" : "s", LocalTime.now().format(HMS)));
        updateTuningSummary();
    }

    // ------------------------------------------------------------------ [BLACKBOX]

    private JComponent buildBlackbox() {
        JPanel p = page(new BorderLayout(0, 12));

        JPanel bar = new JPanel(new BorderLayout());
        bar.setOpaque(false);
        JPanel chips = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        chips.setOpaque(false);
        ButtonGroup group = new ButtonGroup();
        for (FilterChip c : List.of(allChip, critChip, warnChip)) { group.add(c); chips.add(c); }
        allChip.setSelected(true);
        allChip.addActionListener(e -> setLogFilter(null));
        critChip.addActionListener(e -> setLogFilter(Level.CRITICAL));
        warnChip.addActionListener(e -> setLogFilter(Level.WARN));

        JPanel acts = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        acts.setOpaque(false);
        TacticalButton clear = new TacticalButton("CLEAR LOG", CARD_HI, TEXT);
        TacticalButton export = new TacticalButton("EXPORT SUMMARY (.txt)", CARD_HI, TEXT);
        clear.addActionListener(e -> model.clearLog());
        export.addActionListener(e -> exportSummary());
        acts.add(clear);
        acts.add(export);
        bar.add(chips, BorderLayout.WEST);
        bar.add(acts, BorderLayout.EAST);
        p.add(bar, BorderLayout.NORTH);

        logPane.setEditable(false);
        logPane.setBackground(TERMINAL);
        logPane.setForeground(TEXT);
        logPane.setCaretColor(TERMINAL);
        logPane.setFont(mono(Font.PLAIN, 13));
        logPane.setMargin(new Insets(10, 14, 10, 14));
        ((DefaultCaret) logPane.getCaret()).setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        StyledDocument d = logPane.getStyledDocument();
        addStyle(d, "ts", DIM, false);
        addStyle(d, "INFO", CYAN, true);
        addStyle(d, "WARN", AMBER, true);
        addStyle(d, "CRITICAL", RED_HI, true);
        addStyle(d, "msg", TEXT, false);
        addStyle(d, "critmsg", new Color(0xFECACA), false);

        logScroll = new JScrollPane(logPane);
        logScroll.setBorder(BorderFactory.createEmptyBorder());
        logScroll.getViewport().setBackground(TERMINAL);
        logScroll.getVerticalScrollBar().setUnitIncrement(18);

        JLabel termHd = label("blackbox://team10014/session   \u00B7   LIVE", mono(Font.PLAIN, 11), DIM);
        termHd.setOpaque(true);
        termHd.setBackground(CARD);
        termHd.setBorder(new CompoundBorder(new MatteBorder(0, 0, 1, 0, LINE), new EmptyBorder(8, 14, 8, 14)));
        JPanel term = new JPanel(new BorderLayout());
        term.setBorder(new LineBorder(LINE));
        term.add(termHd, BorderLayout.NORTH);
        term.add(logScroll, BorderLayout.CENTER);
        p.add(term, BorderLayout.CENTER);
        return p;
    }

    private void setLogFilter(Level level) {
        logFilter = level;
        renderLog();
    }

    private boolean matches(LogEntry e) { return logFilter == null || e.level() == logFilter; }

    private void renderLog() {
        logPane.setText("");
        for (LogEntry e : model.getLog()) if (matches(e)) insert(e);
        logPane.setCaretPosition(logPane.getDocument().getLength());
        updateChipCounts();
    }

    private void insert(LogEntry e) {
        StyledDocument d = logPane.getStyledDocument();
        try {
            d.insertString(d.getLength(), "[" + e.timestamp() + "] ", d.getStyle("ts"));
            d.insertString(d.getLength(), e.level() + ": ", d.getStyle(e.level().name()));
            d.insertString(d.getLength(), e.message() + "\n", d.getStyle(e.level() == Level.CRITICAL ? "critmsg" : "msg"));
        } catch (BadLocationException ignored) {
            // appending at getLength() cannot be out of range
        }
    }

    private boolean logAtBottom() {
        JScrollBar sb = logScroll.getVerticalScrollBar();
        return sb.getValue() + sb.getModel().getExtent() >= sb.getMaximum() - 40;
    }

    private void updateChipCounts() {
        allChip.setText("ALL  " + model.getLog().size());
        critChip.setText("CRITICAL  " + model.countLog(Level.CRITICAL));
        warnChip.setText("WARNINGS  " + model.countLog(Level.WARN));
    }

    private void exportSummary() {
        String name = "overthrow_10014_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) + "_summary.txt";
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Export BlackBox Summary");
        fc.setSelectedFile(new File(System.getProperty("user.dir"), name));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File f = fc.getSelectedFile();
        if (!f.getName().toLowerCase(Locale.ROOT).endsWith(".txt")) f = new File(f.getParentFile(), f.getName() + ".txt");
        try {
            Files.writeString(f.toPath(), model.buildSummary(), StandardCharsets.UTF_8);
            model.log(Level.INFO, "Exported summary (" + model.getLog().size() + " events) to " + f.getAbsolutePath());
        } catch (IOException ex) {
            model.log(Level.WARN, "Export failed: " + ex.getMessage());
            JOptionPane.showMessageDialog(this, "Could not write file:\n" + ex.getMessage(), "Export failed", JOptionPane.ERROR_MESSAGE);
        }
    }

    // ------------------------------------------------------------------ model callbacks

    @Override
    public void telemetryUpdated() {
        int pass = 0;
        int warn = 0;
        int fail = 0;
        List<String> failing = new ArrayList<>();
        List<String> warning = new ArrayList<>();
        List<CheckResult> checks = model.getChecks();
        for (CheckResult c : checks) {
            StatusCard card = cards.get(c.id());
            if (card != null) card.update(c);
            switch (c.status()) {
                case PASS -> pass++;
                case WARN -> { warn++; warning.add(c.title()); }
                case FAIL -> { fail++; failing.add(c.title()); }
            }
        }
        String now = LocalTime.now().format(HMS);
        Boolean robotGo = model.getRobotAllSystemsGo();
        if (robotGo != null) now += "  ·  robot ALL_SYSTEMS_GO = " + robotGo;
        String sub = fail == 0
                ? String.format("%d / %d checks passing%s  \u00B7  evaluated %s", pass, checks.size(),
                        warn > 0 ? "  \u00B7  " + warn + " warning" + (warn > 1 ? "s" : "") + ": " + String.join(", ", warning) : "", now)
                : String.format("%d fault%s: %s  \u00B7  evaluated %s", fail, fail > 1 ? "s" : "", String.join("  \u00B7  ", failing), now);
        banner.update(fail == 0, pass, warn, fail, sub);
        sparkline.repaint();

        boolean demo = model.isDemo();
        autoBox.setVisible(demo); // live modes show the robot's own chooser selection
        if (demo && !model.getAutoRoutine().equals(autoBox.getSelectedItem())) {
            updatingAutoBox = true;
            autoBox.setSelectedItem(model.getAutoRoutine());
            updatingAutoBox = false;
        }
        scenarioBox.setEnabled(demo);
        runBtn.setEnabled(demo);
        if (modeBox.getSelectedItem() != model.getConnectionMode()) { // e.g. fell back to demo
            updatingModeBox = true;
            modeBox.setSelectedItem(model.getConnectionMode());
            updatingModeBox = false;
        }

        long t = model.getElapsedMs();
        LinkState ls = model.getLinkState();
        badge.setAccent(ls == LinkState.CONNECTED ? GREEN_HI : ls == LinkState.CONNECTING ? RED_HI : AMBER, false);
        badge.setText(model.getLinkLabel() + "   |   SESSION " + TelemetryModel.formatElapsed(t));
        badge.dotOn = ls == LinkState.CONNECTED || (t / 600) % 2 == 0;

        if (masterSwitch.isSelected() != model.isTuningEnabled()) applyTuningEnabled();
        for (ParamRow r : paramRows) r.syncFromRobot();
        updateTuningSummary();
        refreshTabTitles();
    }

    @Override
    public void logEntryAdded(LogEntry e) {
        if (e.level() == Level.CRITICAL && tabs.getSelectedIndex() != 2) unreadCritical++;
        if (matches(e)) {
            boolean stick = logScroll == null || logAtBottom();
            insert(e);
            if (stick) logPane.setCaretPosition(logPane.getDocument().getLength());
        }
        updateChipCounts();
        refreshTabTitles();
    }

    @Override
    public void logCleared() {
        unreadCritical = 0;
        renderLog();
        refreshTabTitles();
    }

    private void refreshTabTitles() {
        if (tabs.getTabCount() < 3) return;
        int sel = tabs.getSelectedIndex();
        long fails = model.getChecks().stream().filter(c -> c.status() == Status.FAIL).count();
        long warns = model.getChecks().stream().filter(c -> c.status() == Status.WARN).count();
        String pre = fails > 0 ? tabBadge(RED_HI, fails + (fails == 1 ? " FAULT" : " FAULTS"))
                : warns > 0 ? tabBadge(AMBER, warns + " WARN") : tabBadge(GREEN_HI, "GO");
        String tune = model.isTuningEnabled() ? tabBadge(AMBER, "LIVE") : tabBadge(DIM, "LOCKED");
        String box = unreadCritical > 0 ? tabBadge(RED_HI, unreadCritical + " CRIT") : "";
        setTabTitle(0, sel, "[PRE-MATCH]", pre);
        setTabTitle(1, sel, "[TUNING]", tune);
        setTabTitle(2, sel, "[BLACKBOX]", box);
    }

    private void setTabTitle(int i, int sel, String name, String badgeHtml) {
        String html = "<html><font color='" + hex(i == sel ? TEXT : MUTED) + "'>" + name + "</font>"
                + (badgeHtml.isEmpty() ? "" : "&nbsp;&nbsp;" + badgeHtml) + "</html>";
        if (!html.equals(tabTitleCache[i])) {
            tabTitleCache[i] = html;
            tabs.setTitleAt(i, html);
        }
    }

    private static String tabBadge(Color c, String text) {
        return "<font color='" + hex(c) + "'>&bull; " + text + "</font>";
    }

    // ================================================================== components

    /** One tunable value: slider + spinner kept in sync, with "pending push" highlighting. */
    private final class ParamRow extends JPanel {
        final TuningParam p;
        final JSlider slider;
        final JSpinner spinner;
        final JLabel robotLabel = new JLabel();
        boolean syncing;
        /** True while the operator has unpushed edits; otherwise the row follows the robot's value. */
        boolean userEdited;

        ParamRow(TuningParam p) {
            super(new GridBagLayout());
            this.p = p;
            setOpaque(false);
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setBorder(new CompoundBorder(new MatteBorder(1, 0, 0, 0, LINE), new EmptyBorder(10, 12, 10, 4)));

            int steps = (int) Math.round((p.max() - p.min()) / p.step());
            slider = new JSlider(0, steps, toIndex(p.defaultValue()));
            slider.setOpaque(false);

            spinner = new JSpinner(new SpinnerNumberModel(p.defaultValue(), p.min(), p.max(), p.step()));
            String pattern = p.decimals() == 0 ? "0" : "0." + "0".repeat(p.decimals());
            JSpinner.NumberEditor ed = new JSpinner.NumberEditor(spinner, pattern);
            spinner.setEditor(ed);
            JFormattedTextField tf = ed.getTextField();
            tf.setFont(mono(Font.BOLD, 14));
            tf.setColumns(7);
            tf.setHorizontalAlignment(SwingConstants.RIGHT);
            tf.setBackground(BG);
            tf.setForeground(TEXT);
            tf.setCaretColor(TEXT);
            spinner.setBorder(new LineBorder(LINE));
            spinner.setPreferredSize(new Dimension(140, 34));

            JPanel lab = vbox();
            lab.add(label(p.label() + (p.unit().isEmpty() ? "" : "  (" + p.unit() + ")"), mono(Font.BOLD, 14), TEXT));
            lab.add(Box.createVerticalStrut(2));
            lab.add(label(p.ntTopic(), mono(Font.PLAIN, 11), DIM));
            lab.setPreferredSize(new Dimension(320, 40));

            robotLabel.setFont(mono(Font.PLAIN, 11));
            robotLabel.setHorizontalAlignment(SwingConstants.RIGHT);
            robotLabel.setPreferredSize(new Dimension(170, 36));

            GridBagConstraints gc = new GridBagConstraints();
            gc.gridy = 0;
            gc.fill = GridBagConstraints.HORIZONTAL;
            gc.gridx = 0;
            add(lab, gc);
            gc.gridx = 1;
            gc.weightx = 1;
            gc.insets = new Insets(0, 16, 0, 16);
            add(slider, gc);
            gc.gridx = 2;
            gc.weightx = 0;
            gc.insets = new Insets(0, 0, 0, 0);
            add(spinner, gc);
            gc.gridx = 3;
            gc.insets = new Insets(0, 12, 0, 0);
            add(robotLabel, gc);

            slider.addChangeListener(e -> {
                if (syncing) return;
                syncing = true;
                spinner.setValue(p.snap(p.min() + slider.getValue() * p.step()));
                syncing = false;
                edited();
            });
            spinner.addChangeListener(e -> {
                if (syncing) return;
                syncing = true;
                slider.setValue(toIndex(staged()));
                syncing = false;
                edited();
            });
            refresh();
        }

        int toIndex(double v) { return (int) Math.round((v - p.min()) / p.step()); }

        double staged() { return p.snap(((Number) spinner.getValue()).doubleValue()); }

        boolean dirty() { return !p.format(staged()).equals(p.format(model.getRobotValue(p))); }

        void setValue(double v) {
            syncing = true;
            spinner.setValue(v);
            slider.setValue(toIndex(v));
            syncing = false;
            userEdited = false;
            refresh();
        }

        /** Follow the robot's applied value unless the operator has staged an edit. */
        void syncFromRobot() {
            double rv = model.getRobotValue(p);
            if (!userEdited && !p.format(staged()).equals(p.format(rv))) setValue(rv);
            else refresh();
        }

        void setLocked(boolean locked) {
            slider.setEnabled(!locked);
            spinner.setEnabled(!locked);
        }

        private void edited() {
            userEdited = true;
            refresh();
            updateTuningSummary();
        }

        void refresh() {
            boolean d = dirty();
            if (!d) userEdited = false;
            robotLabel.setText("<html><div align='right'><font color='" + hex(DIM) + "'>ON ROBOT</font> <font color='"
                    + hex(d ? AMBER : MUTED) + "'>" + p.format(model.getRobotValue(p)) + "</font><br>"
                    + (d ? "<font color='" + hex(AMBER) + "'>PENDING PUSH</font>" : "&nbsp;") + "</div></html>");
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            if (dirty()) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setPaint(new GradientPaint(0, 0, alpha(AMBER, 34), getWidth() * 0.5f, 0, alpha(AMBER, 0)));
                g.fillRect(0, 1, getWidth(), getHeight() - 1);
                g.setColor(AMBER);
                g.fillRect(0, 1, 3, getHeight() - 1);
                g.dispose();
            }
            super.paintComponent(g0);
        }
    }

    /** Pre-match status card with a colored top stripe, status pill, big value and detail lines. */
    private static final class StatusCard extends JPanel {
        private Status status = Status.PASS;
        private final PillLabel pill = new PillLabel("PASS", GREEN_HI, false, true);
        private final JLabel value = new JLabel();
        private final JLabel unit = new JLabel();
        private final JLabel details = new JLabel();
        private final JPanel extraSlot = new JPanel(new BorderLayout());

        StatusCard(CheckResult c) {
            super(new BorderLayout(0, 8));
            setOpaque(false);
            setBorder(new EmptyBorder(18, 18, 12, 18));

            JPanel hd = new JPanel(new BorderLayout(10, 0));
            hd.setOpaque(false);
            JPanel t = vbox();
            t.add(label(c.title(), mono(Font.BOLD, 13), TEXT));
            t.add(Box.createVerticalStrut(3));
            t.add(label(c.subtitle(), mono(Font.PLAIN, 11), DIM));
            JPanel pillWrap = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            pillWrap.setOpaque(false);
            pillWrap.add(pill);
            hd.add(t, BorderLayout.CENTER);
            hd.add(pillWrap, BorderLayout.EAST);

            JPanel body = vbox();
            JPanel valRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            valRow.setOpaque(false);
            valRow.setAlignmentX(Component.LEFT_ALIGNMENT);
            unit.setFont(mono(Font.BOLD, 13));
            unit.setForeground(MUTED);
            unit.setBorder(new EmptyBorder(0, 10, 0, 0));
            valRow.add(value);
            valRow.add(unit);
            extraSlot.setOpaque(false);
            extraSlot.setBorder(new EmptyBorder(8, 0, 0, 0));
            extraSlot.setAlignmentX(Component.LEFT_ALIGNMENT);
            extraSlot.setVisible(false);
            details.setFont(mono(Font.PLAIN, 12));
            details.setForeground(MUTED);
            details.setVerticalAlignment(SwingConstants.TOP);
            details.setBorder(new EmptyBorder(8, 0, 0, 0));
            details.setAlignmentX(Component.LEFT_ALIGNMENT);
            body.add(valRow);
            body.add(extraSlot);
            body.add(details);

            JPanel ft = vbox();
            ft.setBorder(new CompoundBorder(new MatteBorder(1, 0, 0, 0, LINE), new EmptyBorder(8, 0, 0, 0)));
            ft.add(label(c.rule(), mono(Font.BOLD, 10), MUTED));
            ft.add(Box.createVerticalStrut(2));
            ft.add(label("NT: " + c.ntTopic(), mono(Font.PLAIN, 10), DIM));

            JPanel bodyWrap = new JPanel(new BorderLayout()); // keeps content packed at the top
            bodyWrap.setOpaque(false);
            bodyWrap.add(body, BorderLayout.NORTH);

            add(hd, BorderLayout.NORTH);
            add(bodyWrap, BorderLayout.CENTER);
            add(ft, BorderLayout.SOUTH);
            update(c);
        }

        void setExtra(JComponent comp) {
            extraSlot.add(comp, BorderLayout.CENTER);
            extraSlot.setVisible(true);
        }

        void update(CheckResult c) {
            status = c.status();
            Color sc = statusColor(status);
            pill.setText(status.name());
            pill.setAccent(status == Status.FAIL ? RED : sc, status == Status.FAIL);
            value.setText(c.value());
            value.setFont(mono(Font.BOLD, c.value().length() > 10 ? 22 : 36));
            value.setForeground(status == Status.PASS ? TEXT : sc);
            unit.setText(c.unit());
            details.setText("<html>" + c.details().stream()
                    .map(s -> esc(s).replace(" ", "&nbsp;")).collect(Collectors.joining("<br>")) + "</html>");
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = aa(g0);
            int w = getWidth();
            int h = getHeight();
            Color sc = statusColor(status);
            RoundRectangle2D r = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1, h - 1, 14, 14);
            g.setColor(CARD);
            g.fill(r);
            if (status != Status.PASS) {
                g.setPaint(new GradientPaint(0, 0, alpha(sc, 40), 0, h * 0.6f, alpha(sc, 0)));
                g.fill(r);
            }
            g.clip(r);
            g.setColor(sc);
            g.fillRect(0, 0, w, 4);
            g.setClip(null);
            g.setColor(status == Status.PASS ? LINE : alpha(sc, 170));
            g.setStroke(new BasicStroke(status == Status.PASS ? 1f : 1.5f));
            g.draw(r);
            g.dispose();
        }
    }

    /** Big GO / NO-GO banner. Pulses while NO-GO. */
    private static final class Banner extends JComponent {
        private boolean ready = true;
        private int pass;
        private int warn;
        private int fail;
        private String sub = "";
        private final long t0 = System.currentTimeMillis();

        Banner() {
            setPreferredSize(new Dimension(100, 110));
            new javax.swing.Timer(50, e -> { if (!ready) repaint(); }).start();
        }

        void update(boolean ready, int pass, int warn, int fail, String sub) {
            this.ready = ready;
            this.pass = pass;
            this.warn = warn;
            this.fail = fail;
            this.sub = sub;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = aa(g0);
            int w = getWidth();
            int h = getHeight();
            Color c = ready ? GREEN : RED;
            float pulse = ready ? 0f : (float) (0.5 + 0.5 * Math.sin((System.currentTimeMillis() - t0) / 220.0));
            RoundRectangle2D r = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1, h - 1, 18, 18);
            g.setColor(CARD);
            g.fill(r);
            g.setPaint(new GradientPaint(0, 0, alpha(c, ready ? 70 : (int) (70 + 50 * pulse)), w * 0.85f, 0, alpha(c, 8)));
            g.fill(r);
            g.setColor(alpha(c, ready ? 130 : (int) (130 + 120 * pulse)));
            g.setStroke(new BasicStroke(ready ? 1.4f : 2.2f));
            g.draw(r);

            int d = 62;
            int cx = 26;
            int cy = (h - d) / 2;
            g.setColor(c);
            g.fillOval(cx, cy, d, d);
            g.setStroke(new BasicStroke(5.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(ready ? new Color(0x03140D) : Color.WHITE);
            if (ready) {
                Path2D check = new Path2D.Float();
                check.moveTo(cx + 18, cy + 32);
                check.lineTo(cx + 27, cy + 41);
                check.lineTo(cx + 44, cy + 22);
                g.draw(check);
            } else {
                g.drawLine(cx + 21, cy + 21, cx + 41, cy + 41);
                g.drawLine(cx + 41, cy + 21, cx + 21, cy + 41);
            }

            int tx = cx + d + 24;
            g.setFont(mono(Font.BOLD, 28));
            g.setColor(ready ? GREEN_HI : RED_HI);
            g.drawString(ready ? "ALL SYSTEMS GO \u2014 READY FOR MATCH" : "NO-GO \u2014 CHECK FAULTS BELOW", tx, h / 2 - 4);
            g.setFont(mono(Font.PLAIN, 13));
            g.setColor(ready ? MUTED : new Color(0xF3B4BC));
            g.drawString(sub, tx, h / 2 + 22);

            int bw = 82;
            int bh = 64;
            int gap = 10;
            int sx = w - 24 - (bw * 3 + gap * 2);
            int sy = (h - bh) / 2;
            drawStat(g, sx, sy, bw, bh, pass, "PASS", GREEN_HI);
            drawStat(g, sx + bw + gap, sy, bw, bh, warn, "WARN", AMBER);
            drawStat(g, sx + 2 * (bw + gap), sy, bw, bh, fail, "FAIL", RED_HI);
            g.dispose();
        }

        private static void drawStat(Graphics2D g, int x, int y, int w, int h, int n, String label, Color c) {
            g.setColor(new Color(0, 0, 0, 90));
            g.fillRoundRect(x, y, w, h, 10, 10);
            g.setColor(LINE);
            g.setStroke(new BasicStroke(1f));
            g.drawRoundRect(x, y, w, h, 10, 10);
            g.setFont(mono(Font.BOLD, 24));
            g.setColor(c);
            String s = String.valueOf(n);
            g.drawString(s, x + (w - g.getFontMetrics().stringWidth(s)) / 2, y + 32);
            g.setFont(mono(Font.BOLD, 10));
            g.setColor(MUTED);
            g.drawString(label, x + (w - g.getFontMetrics().stringWidth(label)) / 2, y + 52);
        }
    }

    /** Battery voltage history with a dashed 12.50 V threshold line. */
    private static final class Sparkline extends JComponent {
        private final TelemetryModel model;

        Sparkline(TelemetryModel model) {
            this.model = model;
            setPreferredSize(new Dimension(100, 40));
        }

        @Override
        protected void paintComponent(Graphics g0) {
            List<Double> hist = model.getBatteryHistory();
            if (hist.size() < 2) return;
            Graphics2D g = aa(g0);
            int w = getWidth();
            int h = getHeight();
            double lo = Math.min(hist.stream().mapToDouble(Double::doubleValue).min().orElse(12.5), 12.4) - 0.05;
            double hi = Math.max(hist.stream().mapToDouble(Double::doubleValue).max().orElse(12.5), 12.6) + 0.05;
            double threshY = h - 2 - (TelemetryModel.MIN_MATCH_VOLTAGE - lo) / (hi - lo) * (h - 4);
            g.setColor(alpha(AMBER, 170));
            g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{4f, 4f}, 0f));
            g.drawLine(0, (int) threshY, w, (int) threshY);
            Path2D path = new Path2D.Float();
            int cap = TelemetryModel.BATTERY_HISTORY_SIZE - 1;
            int offset = cap + 1 - hist.size();
            for (int i = 0; i < hist.size(); i++) {
                double x = (offset + i) * (w - 1.0) / cap;
                double y = h - 2 - (hist.get(i) - lo) / (hi - lo) * (h - 4);
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            g.setColor(model.getBatteryVoltage() >= TelemetryModel.MIN_MATCH_VOLTAGE ? GREEN : RED_HI);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(path);
            g.dispose();
        }
    }

    /** The big hazard-striped ENABLE OVERTHROW TUNING MODE switch. */
    private static final class MasterSwitch extends JToggleButton {
        MasterSwitch() {
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setPreferredSize(new Dimension(600, 96));
            setToolTipText("Arms or locks all live tuning controls");
            getAccessibleContext().setAccessibleName("Enable Overthrow tuning mode");
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = aa(g0);
            boolean on = isSelected();
            Color accent = on ? AMBER : RED;
            int w = getWidth();
            int h = getHeight();
            RoundRectangle2D r = new RoundRectangle2D.Float(1.5f, 1.5f, w - 3, h - 3, 18, 18);
            g.setColor(CARD);
            g.fill(r);
            g.clip(r);
            g.setColor(alpha(accent, on ? 34 : 22));
            g.setStroke(new BasicStroke(14f));
            for (int x = -h; x < w + h; x += 36) g.drawLine(x, h, x + h, 0);
            g.setClip(null);
            g.setStroke(new BasicStroke(getModel().isRollover() ? 3f : 2.4f));
            g.setColor(accent);
            g.draw(r);

            int tw = 86;
            int th = 42;
            int tx = 28;
            int ty = (h - th) / 2;
            g.setColor(alpha(accent, 60));
            g.fillRoundRect(tx, ty, tw, th, th, th);
            g.setStroke(new BasicStroke(2f));
            g.setColor(accent);
            g.drawRoundRect(tx, ty, tw, th, th, th);
            g.fillOval(on ? tx + tw - 36 : tx + 6, ty + 6, 30, 30);

            int textX = tx + tw + 26;
            g.setFont(mono(Font.BOLD, 23));
            g.setColor(TEXT);
            g.drawString("ENABLE OVERTHROW TUNING MODE", textX, h / 2 - 5);
            g.setFont(mono(Font.BOLD, 13));
            g.setColor(on ? AMBER : RED_HI);
            g.drawString(on ? "ON / ARMED \u2014 LIVE OVERRIDES ENABLED" : "OFF / LOCKED \u2014 ALL TUNING CONTROLS READ-ONLY", textX, h / 2 + 19);

            // padlock (shackle lifts when unlocked)
            int lx = w - 70;
            int ly = h / 2 - 4;
            g.setStroke(new BasicStroke(3.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(accent);
            g.drawArc(lx + 6, ly - 18 - (on ? 8 : 0), 22, 26, 0, 180);
            g.drawLine(lx + 28, ly - 5 - (on ? 8 : 0), lx + 28, ly);
            if (!on) g.drawLine(lx + 6, ly - 5, lx + 6, ly);
            g.fillRoundRect(lx, ly, 34, 26, 6, 6);
            g.dispose();
        }
    }

    /** Flat rounded button. */
    private static final class TacticalButton extends JButton {
        private final Color fill;

        TacticalButton(String text, Color fill, Color fg) {
            super(text);
            this.fill = fill;
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setFont(mono(Font.BOLD, 12));
            setForeground(fg);
            setBorder(new EmptyBorder(10, 18, 10, 18));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = aa(g0);
            boolean en = isEnabled();
            Color c = !en ? alpha(fill, 70) : getModel().isPressed() ? fill.darker() : getModel().isRollover() ? fill.brighter() : fill;
            g.setColor(c);
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
            if (fill.equals(CARD_HI)) {
                g.setColor(getModel().isRollover() && en ? MUTED : LINE);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
            }
            g.dispose();
            super.paintComponent(g0);
        }
    }

    /** Pill-shaped toggle used for the BlackBox log filters. */
    private static final class FilterChip extends JToggleButton {
        private final Color accent;

        FilterChip(String text, Color accent) {
            super(text);
            this.accent = accent;
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setFont(mono(Font.BOLD, 12));
            setBorder(new EmptyBorder(8, 16, 8, 16));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = aa(g0);
            boolean sel = isSelected();
            int w = getWidth() - 1;
            int h = getHeight() - 1;
            g.setColor(sel ? alpha(accent, 36) : CARD);
            g.fillRoundRect(0, 0, w, h, h, h);
            g.setColor(sel ? accent : LINE);
            g.drawRoundRect(0, 0, w, h, h, h);
            g.dispose();
            setForeground(sel ? accent : MUTED);
            super.paintComponent(g0);
        }
    }

    /** Rounded label used for the telemetry badge and status pills. */
    private static final class PillLabel extends JLabel {
        private Color accent;
        private boolean solid;
        private final boolean dot;
        boolean dotOn = true;

        PillLabel(String text, Color accent, boolean solid, boolean dot) {
            super(text);
            this.dot = dot;
            setFont(mono(Font.BOLD, 11));
            setBorder(new EmptyBorder(5, dot ? 26 : 12, 5, 12));
            setAccent(accent, solid);
        }

        void setAccent(Color accent, boolean solid) {
            if (accent.equals(this.accent) && solid == this.solid) return;
            this.accent = accent;
            this.solid = solid;
            setForeground(solid ? Color.WHITE : accent);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = aa(g0);
            int w = getWidth() - 1;
            int h = getHeight() - 1;
            g.setColor(solid ? accent : alpha(accent, 30));
            g.fillRoundRect(0, 0, w, h, h, h);
            if (!solid) {
                g.setColor(alpha(accent, 150));
                g.drawRoundRect(0, 0, w, h, h, h);
            }
            if (dot && dotOn) {
                g.setColor(solid ? Color.WHITE : accent);
                g.fillOval(12, (getHeight() - 8) / 2, 8, 8);
            }
            g.dispose();
            super.paintComponent(g0);
        }
    }

    private static class RoundedPanel extends JPanel {
        private final Color fill;
        private final Color border;

        RoundedPanel(LayoutManager lm, Color fill, Color border) {
            super(lm);
            this.fill = fill;
            this.border = border;
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = aa(g0);
            g.setColor(fill);
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
            g.setColor(border);
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
            g.dispose();
        }
    }

    /** Scroll view that follows the viewport width so rows stretch instead of scrolling sideways. */
    private static final class TrackWidthPanel extends JPanel implements Scrollable {
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 18; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return r.height - 40; }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    /** Flat dark tabs with an underline on the selected one. */
    private static final class TacticalTabsUI extends BasicTabbedPaneUI {
        @Override
        protected void installDefaults() {
            super.installDefaults();
            tabInsets = new Insets(12, 22, 12, 22);
            selectedTabPadInsets = new Insets(0, 0, 0, 0);
            tabAreaInsets = new Insets(0, 12, 0, 12);
            contentBorderInsets = new Insets(0, 0, 0, 0);
        }

        @Override
        protected void paintTabBackground(Graphics g, int placement, int index, int x, int y, int w, int h, boolean selected) {
            g.setColor(selected ? BG : HEADER_BG);
            g.fillRect(x, y, w, h);
            if (selected) {
                g.setColor(TEXT);
                g.fillRect(x, y + h - 3, w, 3);
            }
        }

        @Override protected void paintTabBorder(Graphics g, int p, int i, int x, int y, int w, int h, boolean s) { }

        @Override protected void paintFocusIndicator(Graphics g, int p, Rectangle[] r, int i, Rectangle ir, Rectangle tr, boolean s) { }

        @Override protected void paintContentBorder(Graphics g, int placement, int selectedIndex) { }

        @Override protected int getTabLabelShiftY(int placement, int index, boolean selected) { return 0; }

        @Override protected int getTabLabelShiftX(int placement, int index, boolean selected) { return 0; }
    }

    /** Overthrow logo: red delta with a white inner chevron. */
    private static final class LogoIcon implements Icon {
        private final int size;

        LogoIcon(int size) { this.size = size; }

        @Override public int getIconWidth() { return size; }

        @Override public int getIconHeight() { return size; }

        @Override
        public void paintIcon(Component c, Graphics g0, int x, int y) {
            Graphics2D g = aa(g0);
            g.translate(x, y);
            float s = size / 40f;
            g.scale(s, s);
            g.setColor(new Color(0x1A0A0C));
            g.fillRoundRect(1, 1, 38, 38, 9, 9);
            g.setColor(RED);
            g.setStroke(new BasicStroke(1.6f));
            g.drawRoundRect(1, 1, 38, 38, 9, 9);
            g.setStroke(new BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            Path2D outer = new Path2D.Float();
            outer.moveTo(8, 30);
            outer.lineTo(20, 9);
            outer.lineTo(32, 30);
            outer.closePath();
            g.draw(outer);
            g.setColor(TEXT);
            Path2D inner = new Path2D.Float();
            inner.moveTo(14, 30);
            inner.lineTo(20, 19);
            inner.lineTo(26, 30);
            g.draw(inner);
            g.dispose();
        }
    }

    // ================================================================== theme + helpers

    /** Installs a dark Metal theme so stock Swing widgets (combos, spinners, sliders, scrollbars) match. */
    public static void installTheme() {
        try {
            MetalLookAndFeel.setCurrentTheme(new DarkMetalTheme());
            UIManager.setLookAndFeel(new MetalLookAndFeel());
        } catch (Exception ignored) {
            // fall back to whatever look and feel is active
        }
        UIManager.put("Panel.background", BG);
        UIManager.put("Label.foreground", TEXT);
        UIManager.put("Button.disabledText", DIM);
        UIManager.put("ToggleButton.disabledText", DIM);
        UIManager.put("ComboBox.background", CARD_HI);
        UIManager.put("ComboBox.foreground", TEXT);
        UIManager.put("ComboBox.selectionBackground", new Color(0x334155));
        UIManager.put("ComboBox.selectionForeground", TEXT);
        UIManager.put("ComboBox.disabledForeground", DIM);
        UIManager.put("FormattedTextField.inactiveForeground", DIM);
        UIManager.put("FormattedTextField.inactiveBackground", CARD);
        UIManager.put("ScrollBar.width", 12);
        for (String k : List.of("ScrollBar.background", "ScrollBar.track", "ScrollBar.shadow", "ScrollBar.highlight", "ScrollBar.darkShadow")) {
            UIManager.put(k, BG);
        }
        for (String k : List.of("ScrollBar.thumb", "ScrollBar.thumbShadow", "ScrollBar.thumbHighlight", "ScrollBar.thumbDarkShadow")) {
            UIManager.put(k, new Color(0x3A4250));
        }
        UIManager.put("ToolTip.background", CARD_HI);
        UIManager.put("ToolTip.foreground", TEXT);
        UIManager.put("ToolTip.border", new LineBorder(LINE));
        UIManager.put("OptionPane.background", CARD);
        UIManager.put("OptionPane.messageForeground", TEXT);
        UIManager.put("TabbedPane.contentOpaque", Boolean.FALSE);
    }

    private static final class DarkMetalTheme extends DefaultMetalTheme {
        @Override public String getName() { return "Overthrow Dark"; }
        @Override protected ColorUIResource getPrimary1() { return new ColorUIResource(CYAN); }
        @Override protected ColorUIResource getPrimary2() { return new ColorUIResource(0x3B4A5E); }
        @Override protected ColorUIResource getPrimary3() { return new ColorUIResource(0x334155); }
        @Override protected ColorUIResource getSecondary1() { return new ColorUIResource(LINE); }
        @Override protected ColorUIResource getSecondary2() { return new ColorUIResource(0x3A4250); }
        @Override protected ColorUIResource getSecondary3() { return new ColorUIResource(CARD); }
        @Override protected ColorUIResource getBlack() { return new ColorUIResource(TEXT); }
        @Override protected ColorUIResource getWhite() { return new ColorUIResource(0x16191E); }
        @Override public ColorUIResource getFocusColor() { return new ColorUIResource(CYAN); }
        @Override public ColorUIResource getInactiveControlTextColor() { return new ColorUIResource(DIM); }
        @Override public ColorUIResource getInactiveSystemTextColor() { return new ColorUIResource(DIM); }
        @Override public FontUIResource getControlTextFont() { return new FontUIResource(sans(Font.PLAIN, 13)); }
        @Override public FontUIResource getSystemTextFont() { return new FontUIResource(sans(Font.PLAIN, 13)); }
        @Override public FontUIResource getUserTextFont() { return new FontUIResource(sans(Font.PLAIN, 13)); }
        @Override public FontUIResource getMenuTextFont() { return new FontUIResource(sans(Font.PLAIN, 13)); }
    }

    static Font mono(int style, float size) {
        return FONT_CACHE.computeIfAbsent(MONO + style + "/" + size, k -> new Font(MONO, style, 1).deriveFont(size));
    }

    static Font sans(int style, float size) {
        return FONT_CACHE.computeIfAbsent(SANS + style + "/" + size, k -> new Font(SANS, style, 1).deriveFont(size));
    }

    private static String pickFamily(String fallback, String... names) {
        Set<String> available = Set.of(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames());
        return Arrays.stream(names).filter(available::contains).findFirst().orElse(fallback);
    }

    private static Graphics2D aa(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }

    static Color statusColor(Status s) {
        return switch (s) {
            case PASS -> GREEN_HI;
            case WARN -> AMBER;
            case FAIL -> RED_HI;
        };
    }

    static Color alpha(Color c, int a) {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), Math.max(0, Math.min(255, a)));
    }

    private static String hex(Color c) { return String.format("#%06X", c.getRGB() & 0xFFFFFF); }

    private static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    private static String html(Color c, String text) { return "<html><font color='" + hex(c) + "'>" + esc(text) + "</font></html>"; }

    private static JLabel label(String text, Font font, Color color) {
        JLabel l = new JLabel(text);
        l.setFont(font);
        l.setForeground(color);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private static JPanel vbox() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }

    private static JPanel labeled(String text, JComponent c) {
        JPanel p = vbox();
        p.add(label(text, mono(Font.BOLD, 10), DIM));
        p.add(Box.createVerticalStrut(3));
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        c.setMaximumSize(c.getPreferredSize());
        p.add(c);
        return p;
    }

    private static JPanel centered(JComponent c) {
        JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(false);
        p.add(c);
        return p;
    }

    private static JPanel page(LayoutManager lm) {
        JPanel p = new JPanel(lm);
        p.setBackground(BG);
        p.setBorder(new CompoundBorder(new MatteBorder(1, 0, 0, 0, LINE), new EmptyBorder(20, 22, 16, 22)));
        return p;
    }

    private static void styleCombo(JComboBox<?> box) {
        box.setFont(mono(Font.BOLD, 13));
        box.setBackground(CARD_HI);
        box.setForeground(TEXT);
        box.setFocusable(false);
        box.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    private static void addStyle(StyledDocument d, String name, Color c, boolean bold) {
        Style s = d.addStyle(name, null);
        StyleConstants.setForeground(s, c);
        StyleConstants.setBold(s, bold);
        StyleConstants.setFontFamily(s, MONO);
        StyleConstants.setFontSize(s, 13);
    }

    private static BufferedImage iconImage() {
        BufferedImage img = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        new LogoIcon(64).paintIcon(null, g, 0, 0);
        g.dispose();
        return img;
    }
}
