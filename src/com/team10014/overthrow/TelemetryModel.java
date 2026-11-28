package com.team10014.overthrow;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.Timer;

/**
 * Robot telemetry model for Overthrow. It holds robot state, evaluates the pre-match readiness
 * checks, owns the BlackBox event log and the tuning values.
 *
 * <p>Three {@link ConnectionMode}s feed the same set of "unified" telemetry fields, which the checks read:
 * <ul>
 *   <li>{@link ConnectionMode#REAL_ROBOT} / {@link ConnectionMode#SIMULATION}: an {@link NtRobotLink}
 *       NT4 client reads {@code /Overthrow/...} and {@code /AdvantageKit/...} topics published by
 *       {@code frc.robot.overthrow} on the robot;
 *   <li>{@link ConnectionMode#DEMO}: the built-in simulator with test fault scenarios.
 * </ul>
 *
 * <p>Threading: everything runs on the Swing EDT. The 200 ms {@link javax.swing.Timer} polls the NT
 * client, whose reads are non-blocking cached values, so no NT callbacks or locking are needed.
 */
public final class TelemetryModel {

    // ------------------------------------------------------------------ public types

    public enum Status { PASS, WARN, FAIL }

    public enum Level { INFO, WARN, CRITICAL }

    public enum ConnectionMode {
        REAL_ROBOT("Real Robot (10.100.14.2)"),
        SIMULATION("WPILib Simulation (localhost)"),
        DEMO("Offline Demo");

        private final String label;

        ConnectionMode(String label) { this.label = label; }

        @Override public String toString() { return label; }
    }

    public enum LinkState { DEMO, CONNECTING, CONNECTED }

    public enum Scenario {
        NOMINAL("All Systems Nominal"),
        LOW_BATTERY("Low Battery (< 12.5V)"),
        CAN_DROPOUT("CAN Bus Dropout"),
        BROWNOUT("Brownout Event");

        private final String label;

        Scenario(String label) { this.label = label; }

        @Override public String toString() { return label; }
    }

    /** One BlackBox log line. {@code elapsedMs} is time since the console started. */
    public record LogEntry(long elapsedMs, Level level, String message) {
        public String timestamp() { return formatElapsed(elapsedMs); }
        public String format() { return "[" + timestamp() + "] " + level + ": " + message; }
    }

    /** Result of one pre-match check, ready for the UI to display. */
    public record CheckResult(String id, String title, String subtitle, String rule, String ntTopic,
                              Status status, String value, String unit, List<String> details,
                              String logMessage) { }

    public record CanDevice(int id, String name, String type) {
        public String label() {
            return type.isEmpty() ? name + " (ID " + id + ")" : name + " " + type + " (ID " + id + ")";
        }
    }

    /** A live-tunable constant. {@code ntTopic} matches the robot's {@code OverthrowTunable} key under /Tuning. */
    public record TuningParam(String group, String label, String unit, String ntTopic,
                              double min, double max, double step, double defaultValue, int decimals) {
        public String format(double v) { return String.format(Locale.US, "%." + decimals + "f", v); }

        /** Clamp to range, snap to the step grid and round to the displayed precision. */
        public double snap(double v) {
            double s = min + Math.round((v - min) / step) * step;
            s = Math.max(min, Math.min(max, s));
            double scale = Math.pow(10, decimals);
            return Math.round(s * scale) / scale;
        }
    }

    /** UI hook. Every callback is delivered on the EDT. */
    public interface Listener {
        void telemetryUpdated();
        default void logEntryAdded(LogEntry entry) { }
        default void logCleared() { }
    }

    // ------------------------------------------------------------------ constants

    public static final double MIN_MATCH_VOLTAGE = 12.5;
    public static final double TEMP_WARN_C = 50.0;
    public static final double TEMP_FAIL_C = 70.0;
    public static final String ROBOT_ADDRESS = "10.100.14.2"; // 10.TE.AM.2 for team 10014

    /** Demo-mode robot. In live modes the device list comes from the robot. */
    public static final List<CanDevice> CAN_DEVICES = List.of(
            new CanDevice(1, "Power Distribution Hub", ""),
            new CanDevice(2, "Pigeon2 IMU", ""),
            new CanDevice(11, "FL Drive", "TalonFX"), new CanDevice(12, "FL Steer", "TalonFX"),
            new CanDevice(13, "FR Drive", "TalonFX"), new CanDevice(14, "FR Steer", "TalonFX"),
            new CanDevice(15, "BL Drive", "TalonFX"), new CanDevice(16, "BL Steer", "TalonFX"),
            new CanDevice(17, "BR Drive", "TalonFX"), new CanDevice(18, "BR Steer", "TalonFX"),
            new CanDevice(31, "Shooter Left", "TalonFX"), new CanDevice(32, "Shooter Right", "TalonFX"),
            new CanDevice(41, "Intake Roller", "SPARK MAX"),
            new CanDevice(51, "Arm Pivot", "TalonFX"));

    /** Demo-mode auto chooser. In live modes the selection is read from the robot. */
    public static final List<String> AUTO_ROUTINES = List.of(
            "None", "4-Note Center Amp", "3-Note Source Side", "2-Piece + Mobility", "Leave Community Only");

    /** Keys must match the robot's {@code new OverthrowTunable("<key>", ...)} calls (topic = /Tuning/<key>). */
    public static final List<TuningParam> TUNING_PARAMS = List.of(
            new TuningParam("Swerve Drive PID", "kP", "", "/Tuning/Swerve/Drive/kP", 0, 2, 0.005, 0.35, 3),
            new TuningParam("Swerve Drive PID", "kI", "", "/Tuning/Swerve/Drive/kI", 0, 0.5, 0.001, 0.0, 3),
            new TuningParam("Swerve Drive PID", "kD", "", "/Tuning/Swerve/Drive/kD", 0, 0.2, 0.001, 0.012, 3),
            new TuningParam("Shooter", "Target RPM", "RPM", "/Tuning/Shooter/TargetRPM", 0, 6000, 50, 4200, 0),
            new TuningParam("Intake", "Intake Speed", "% out", "/Tuning/Intake/Speed", -1, 1, 0.05, 0.80, 2));

    public static final int BATTERY_HISTORY_SIZE = 150;

    private static final int TICK_MS = 200;
    private static final int MAX_LOG = 5000;
    private static final double STALE_SECONDS = 1.5;
    private static final Set<String> NO_AUTO_NAMES = Set.of("", "none", "do nothing", "nothing");
    private static final Pattern ROBOT_LINE = Pattern.compile("^\\[([^\\]]*)\\]\\s+(INFO|WARN|CRITICAL):\\s*(.*)$");
    private static final Preferences PREFS = Preferences.userRoot().node("com/team10014/overthrow");

    // ------------------------------------------------------------------ core state

    private final Random rng = new Random();
    private final long startMs = System.currentTimeMillis();
    private final Timer timer = new Timer(TICK_MS, e -> tick());
    private final List<Listener> listeners = new ArrayList<>();
    private final List<LogEntry> log = new ArrayList<>();

    private ConnectionMode mode = ConnectionMode.DEMO;
    private NtRobotLink link;
    private boolean linkConnected;
    private String linkAddress = "";
    private long connectedSinceMs;
    private boolean missingDataLogged;
    private long lastTopicScanMs;
    private String robotTopicSummary = "waiting for the topic list";

    // ------------------------------------------------------------------ unified telemetry (demo or NT fill these)

    private boolean hasData = true;
    private String noDataReason = "";
    private double preMatchAgeSec;
    private boolean staleLogged;
    private Boolean robotAllSystemsGo; // null in demo mode

    private boolean batteryKnown = true; // false when the robot publishes no battery voltage at all
    private double battery = 12.84;
    private double batteryMin = 12.84;
    private int brownouts;
    private boolean prevBrownedOut;
    private final Deque<Double> batteryHistory = new ArrayDeque<>();

    private int canExpected;
    private List<String> canMissing = List.of();
    private double canUtil;

    private boolean gyroRegistered = true;
    private boolean gyroConnected = true;
    private double gyroYaw = Double.NaN;
    private double gyroRate = Double.NaN;

    private boolean visionConfigured = true;
    private boolean visionOk = true;
    private double visionAgeMs = -1;
    private double visionFps = Double.NaN;
    private double visionLatencyMs = Double.NaN;
    private int visionTags = -1;
    private long heartbeatCount = -1;

    private String autoRoutine = "4-Note Center Amp";

    private double maxTempC;
    private String hottestLabel = "";
    private List<String> topTempLines = List.of();
    private int motorCount;

    private boolean fmsAttached;
    private boolean robotEnabled;
    private boolean hasDriverStation;

    // ------------------------------------------------------------------ demo simulator state

    private static final class Motor {
        final CanDevice dev;
        final double base;
        double target;
        double temp;

        Motor(CanDevice dev, double base) { this.dev = dev; this.base = base; this.target = base; this.temp = base; }
    }

    private Scenario scenario = Scenario.NOMINAL;
    private long scenarioStartMs = startMs;
    private int brownoutPhase;
    private double simBatteryBase = 12.84;
    private boolean simBatterySnap;
    private final Set<Integer> simOffline = new HashSet<>();
    private boolean simVisionAlive = true;
    private long simLastHeartbeatMs = startMs;
    private final List<Motor> simMotors = new ArrayList<>();
    private long nextAmbientMs = startMs + 8000;

    // ------------------------------------------------------------------ tuning + readiness state

    private boolean tuningEnabled;
    private final Map<TuningParam, Double> robotTuning = new LinkedHashMap<>();
    private final Map<TuningParam, Double> robotDefaults = new LinkedHashMap<>();
    private boolean robotHasTuningGate;
    private boolean robotTuningLocked = true;
    private String robotLockReason = "";

    private List<CheckResult> checks = List.of();
    private final Map<String, Status> prevStatus = new HashMap<>();
    private Boolean prevReady;

    public TelemetryModel() {
        for (CanDevice d : CAN_DEVICES) {
            if (d.type().isEmpty()) continue;
            double base = d.name().contains("Drive") ? rand(33, 37) : d.name().contains("Steer") ? rand(28, 31) : rand(31, 35);
            simMotors.add(new Motor(d, base));
        }
        for (TuningParam p : TUNING_PARAMS) {
            robotTuning.put(p, p.defaultValue());
            robotDefaults.put(p, p.defaultValue());
        }
        for (int i = 0; i < 60; i++) batteryHistory.addLast(battery + rand(-0.015, 0.015));

        log(Level.INFO, "Overthrow console v0.2 started — Team 10014 \"Rebellion\"");
        simulate(System.currentTimeMillis());
        checks = buildChecks(); // so the UI can lay out its cards; readiness logging starts with the first tick
    }

    /** Starts the update loop in {@code initialMode} (or the last mode used, if null). */
    public void start(ConnectionMode initialMode) {
        ConnectionMode m = initialMode != null ? initialMode : savedMode();
        if (m == ConnectionMode.DEMO) log(Level.INFO, "Offline Demo mode — simulated telemetry, test scenarios enabled");
        else setConnectionMode(m);
        timer.start();
    }

    public void stop() {
        timer.stop();
        closeLink();
    }

    public void addListener(Listener l) { listeners.add(l); }

    // ------------------------------------------------------------------ connection mode

    public ConnectionMode getConnectionMode() { return mode; }

    public boolean isDemo() { return mode == ConnectionMode.DEMO; }

    public LinkState getLinkState() {
        return mode == ConnectionMode.DEMO ? LinkState.DEMO : linkConnected ? LinkState.CONNECTED : LinkState.CONNECTING;
    }

    /** Short status text for the header badge. */
    public String getLinkLabel() {
        return switch (getLinkState()) {
            case DEMO -> "OFFLINE DEMO · SIMULATED";
            case CONNECTING -> mode == ConnectionMode.REAL_ROBOT ? "CONNECTING · TEAM 10014" : "CONNECTING · " + NtRobotLink.SIM_HOST;
            case CONNECTED -> "LIVE NT4 · " + linkAddress + (fmsAttached ? " · FMS" : "");
        };
    }

    public void setConnectionMode(ConnectionMode m) {
        if (m == mode && (m == ConnectionMode.DEMO || link != null)) return;
        closeLink();
        mode = m;
        linkConnected = false;
        linkAddress = "";
        prevStatus.clear();
        prevReady = null;
        resetTelemetry();
        PREFS.put("connectionMode", m.name());

        if (m == ConnectionMode.DEMO) {
            log(Level.INFO, "Switched to Offline Demo — simulated telemetry, test scenarios enabled");
            applyScenario(Scenario.NOMINAL);
        } else {
            try {
                link = new NtRobotLink(m == ConnectionMode.SIMULATION, TUNING_PARAMS.stream().map(TuningParam::ntTopic).toList());
                link.setArmed(tuningEnabled);
                log(Level.INFO, m == ConnectionMode.REAL_ROBOT
                        ? "Connecting to team 10014 robot over NT4 (10.100.14.2 / roboRIO-10014-FRC.local / USB 172.22.11.2)…"
                        : "Connecting to WPILib simulation over NT4 at " + NtRobotLink.SIM_HOST + ":5810…");
            } catch (Throwable t) { // UnsatisfiedLinkError / NoClassDefFoundError when ntcore isn't available
                link = null;
                mode = ConnectionMode.DEMO;
                String why = t instanceof UnsatisfiedLinkError
                        ? "ntcore native libraries not found on java.library.path"
                        : t.getClass().getSimpleName() + ": " + t.getMessage();
                log(Level.CRITICAL, "Could not start the NetworkTables client (" + why
                        + "). Launch with 'gradlew run' or build/install/overthrow/bin/overthrow.bat. Falling back to Offline Demo.");
            }
        }
        tick();
    }

    private ConnectionMode savedMode() {
        try {
            return ConnectionMode.valueOf(PREFS.get("connectionMode", ConnectionMode.DEMO.name()));
        } catch (IllegalArgumentException e) {
            return ConnectionMode.DEMO;
        }
    }

    private void closeLink() {
        if (link != null) {
            link.close();
            link = null;
        }
    }

    private void resetTelemetry() {
        batteryKnown = mode == ConnectionMode.DEMO;
        battery = batteryMin = 12.84;
        brownouts = 0;
        batteryHistory.clear();
        robotAllSystemsGo = null;
        staleLogged = false;
        fmsAttached = robotEnabled = hasDriverStation = false;
        robotHasTuningGate = false;
        robotTuningLocked = true;
        robotLockReason = "";
        for (TuningParam p : TUNING_PARAMS) {
            robotTuning.put(p, p.defaultValue());
            robotDefaults.put(p, p.defaultValue());
        }
    }

    // ------------------------------------------------------------------ main loop

    private void tick() {
        long now = System.currentTimeMillis();
        if (mode == ConnectionMode.DEMO) {
            runScenarioScript(now);
            simulate(now);
            ambientChatter(now);
        } else {
            pollRobot();
        }
        evaluate(now);
        fireUpdated();
    }

    // ------------------------------------------------------------------ live robot (NT4)

    private void pollRobot() {
        if (link == null) return;
        boolean connected = link.isConnected();
        if (connected != linkConnected) {
            linkConnected = connected;
            if (connected) {
                connectedSinceMs = System.currentTimeMillis();
                missingDataLogged = false;
                lastTopicScanMs = 0;
                linkAddress = link.serverAddress();
                log(Level.INFO, "Connected to robot NT4 server at " + linkAddress);
            } else {
                log(Level.CRITICAL, "Lost NT4 connection to " + (linkAddress.isEmpty() ? "robot" : linkAddress) + " — retrying");
            }
        }
        for (String line : link.pollBlackBox()) logRobotEvent(line);

        // Tuning arm + heartbeat (robot re-locks if the heartbeat stops for 2 s)
        link.setArmed(tuningEnabled);
        if (tuningEnabled) link.beat();

        if (!connected) {
            setNoData(mode == ConnectionMode.REAL_ROBOT
                    ? "Waiting for robot — is the laptop on the robot radio / USB / tether?"
                    : "Waiting for simulation — run 'Simulate Robot Code' in the robot project");
            return;
        }

        NtRobotLink.Snapshot s = link.read();

        // Driver Station state from AdvantageKit
        hasDriverStation = s.hasDriverStation();
        if (s.fmsAttached() != fmsAttached) {
            fmsAttached = s.fmsAttached();
            log(fmsAttached ? Level.WARN : Level.INFO, fmsAttached ? "FMS attached — robot has locked live tuning" : "FMS detached");
        }
        if (s.dsEnabled() != robotEnabled) {
            robotEnabled = s.dsEnabled();
            log(Level.INFO, robotEnabled ? "Robot ENABLED" : "Robot DISABLED");
        }

        // Battery is live even while enabled (AdvantageKit SystemStats)
        batteryKnown = s.hasBattery();
        if (batteryKnown) {
            battery = s.batteryVolts();
            batteryMin = Math.min(batteryMin, battery);
            pushBatteryHistory();
        }
        if (s.brownedOut() && !prevBrownedOut) brownouts++;
        prevBrownedOut = s.brownedOut();

        // Tuning
        robotHasTuningGate = s.hasTuningGate();
        robotTuningLocked = s.tuningLocked();
        robotLockReason = s.tuningLockReason();
        for (TuningParam p : TUNING_PARAMS) {
            double v = link.robotTuningValue(p.ntTopic());
            if (Double.isFinite(v)) robotTuning.put(p, v);
            double d = link.robotDefault(p.ntTopic());
            if (Double.isFinite(d)) robotDefaults.put(p, d);
        }

        if (!s.hasPreMatch()) {
            long nowMs = System.currentTimeMillis();
            if (nowMs - lastTopicScanMs > 2000) { // topic list arrives shortly after connecting; rescan every 2 s
                lastTopicScanMs = nowMs;
                robotTopicSummary = link.describeRobotTopics();
            }
            long waitedSec = (nowMs - connectedSinceMs) / 1000;
            boolean robotCodeRunning = robotTopicSummary.contains("AdvantageKit present");
            if (robotCodeRunning && waitedSec < 120) { // AdvantageKit is up: Overthrow data follows once robot init finishes
                setNoData(f("Robot code is starting up (%d s so far) — Overthrow data appears once robot init finishes "
                        + "(~60 s on a roboRIO 1, ~15 s on a roboRIO 2)", waitedSec));
                return;
            }
            setNoData("Robot code isn't publishing Overthrow data — " + robotTopicSummary
                    + ". Deploy code with frc.robot.overthrow (see robot/README.md).");
            if (!missingDataLogged && nowMs - connectedSinceMs > 3000) {
                missingDataLogged = true;
                log(Level.WARN, "Connected to " + linkAddress + ", but " + robotTopicSummary
                        + ". Deploy robot code that runs OverthrowDiagnostics / OverthrowBlackBox (see robot/README.md).");
            }
            return;
        }
        if (!hasData) { // first data after (re)connect: don't log every card as a "transition"
            prevStatus.clear();
            prevReady = null;
        }
        hasData = true;
        preMatchAgeSec = s.preMatchAgeSec();
        boolean stale = preMatchAgeSec > STALE_SECONDS;
        if (stale && !staleLogged) log(Level.INFO, "Pre-match checks paused — robot is enabled (OverthrowDiagnostics only runs while disabled)");
        staleLogged = stale;
        robotAllSystemsGo = s.allSystemsGo();

        canExpected = (int) s.canExpected();
        canMissing = List.of(s.canMissing());
        canUtil = s.canUtilization();
        gyroRegistered = s.gyroRegistered();
        gyroConnected = s.gyroConnected();
        gyroYaw = gyroRate = Double.NaN;
        visionConfigured = s.visionConfigured();
        visionOk = s.visionOk();
        visionAgeMs = s.visionAgeMs();
        visionFps = visionLatencyMs = Double.NaN;
        visionTags = -1;
        heartbeatCount = -1;
        autoRoutine = s.autoSelected();
        maxTempC = s.maxTempC();
        hottestLabel = s.hottest();
        motorCount = (int) s.motorCount();
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < Math.min(s.topNames().length, s.topTempsC().length); i++) {
            lines.add(f("%-14s %5.1f °C", s.topNames()[i], s.topTempsC()[i]));
        }
        topTempLines = lines;
    }

    private void setNoData(String reason) {
        hasData = false;
        noDataReason = reason;
        prevStatus.clear();
        prevReady = null;
    }

    private void logRobotEvent(String line) {
        if (line == null || line.isBlank()) return;
        Matcher m = ROBOT_LINE.matcher(line.trim());
        if (m.matches()) log(Level.valueOf(m.group(2)), "[robot " + m.group(1) + "] " + m.group(3));
        else log(Level.INFO, "[robot] " + line.trim());
    }

    // ------------------------------------------------------------------ demo scenarios

    public Scenario getScenario() { return scenario; }

    /** Demo mode only: reset to a healthy baseline, then inject the chosen fault. */
    public void applyScenario(Scenario s) {
        if (mode != ConnectionMode.DEMO) {
            log(Level.WARN, "Test scenarios only run in Offline Demo mode");
            return;
        }
        scenario = s;
        scenarioStartMs = System.currentTimeMillis();
        brownoutPhase = 0;
        simBatteryBase = 12.84 + rand(-0.04, 0.04);
        simBatterySnap = false;
        simOffline.clear();
        simVisionAlive = true;
        for (Motor m : simMotors) m.target = m.base;

        log(Level.INFO, "Test scenario injected: \"" + s + "\"");
        switch (s) {
            case LOW_BATTERY -> simBatteryBase = 12.31;
            case CAN_DROPOUT -> simOffline.addAll(List.of(12, 32, 41));
            case BROWNOUT -> {
                log(Level.WARN, "Heavy current draw — PDH total 386 A (drive stall + shooter spin-up)");
                simMotor(31).target = 56;
                simMotor(32).target = 49;
            }
            default -> { }
        }
    }

    private void runScenarioScript(long now) {
        if (scenario != Scenario.BROWNOUT) return;
        long t = now - scenarioStartMs;
        if (brownoutPhase == 0 && t >= 450) {
            brownoutPhase = 1;
            simBatteryBase = 7.8;
            battery = 7.8;
            simBatterySnap = true;
            brownouts++;
            log(Level.CRITICAL, "Battery dipped to 7.8V — Brownout triggered (roboRIO disabled motor outputs)");
        } else if (brownoutPhase == 1 && t >= 800) {
            brownoutPhase = 2;
            simOffline.addAll(List.of(2, 11, 13, 15, 17, 31));
            simVisionAlive = false;
        } else if (brownoutPhase == 2 && t >= 2300) {
            brownoutPhase = 3;
            simBatteryBase = 11.94;
            simBatterySnap = false;
            log(Level.INFO, "Load released — battery recovering (11.9 V resting)");
        } else if (brownoutPhase == 3 && t >= 4300) {
            brownoutPhase = 4;
            simOffline.clear();
            simVisionAlive = true;
            log(Level.INFO, "Devices re-enumerated on CAN and coprocessor rebooted after brownout");
        } else if (brownoutPhase == 4 && t >= 5000) {
            brownoutPhase = 5;
            log(Level.WARN, "Sticky BROWNOUT fault latched on roboRIO — swap battery and clear sticky faults before queuing");
        }
    }

    /** Demo simulator: advances the fake robot and copies it into the unified telemetry fields. */
    private void simulate(long now) {
        hasData = true;
        if (simBatterySnap) {
            battery = simBatteryBase + rand(-0.03, 0.03);
        } else {
            battery += (simBatteryBase - battery) * 0.12 + rand(-0.012, 0.012);
            if (rng.nextDouble() < 0.03) battery -= rand(0.03, 0.09);
        }
        batteryMin = Math.min(batteryMin, battery);
        pushBatteryHistory();

        canExpected = CAN_DEVICES.size();
        canMissing = CAN_DEVICES.stream().filter(d -> simOffline.contains(d.id())).map(CanDevice::label).toList();
        canUtil = clamp((Double.isFinite(canUtil) && canUtil > 0 ? canUtil : 34) + rand(-1.2, 1.2), 28, 42);

        gyroRegistered = true;
        gyroConnected = !simOffline.contains(2);
        gyroRate = rand(-0.02, 0.025);
        gyroYaw = (((Double.isFinite(gyroYaw) ? gyroYaw : 0) + gyroRate * TICK_MS / 1000.0 + 180) % 360 + 360) % 360 - 180;

        visionConfigured = true;
        if (simVisionAlive) {
            visionFps = clamp((Double.isFinite(visionFps) && visionFps > 0 ? visionFps : 30) + rand(-0.8, 0.8), 26, 31);
            visionLatencyMs = clamp((Double.isFinite(visionLatencyMs) ? visionLatencyMs : 21) + rand(-2, 2), 16, 32);
            if (rng.nextDouble() < 0.05 || visionTags < 0) visionTags = rng.nextInt(4);
            if (now - simLastHeartbeatMs >= 480) { heartbeatCount = Math.max(0, heartbeatCount) + 1; simLastHeartbeatMs = now; }
        } else {
            visionFps = 0;
        }
        visionAgeMs = now - simLastHeartbeatMs;
        visionOk = simVisionAlive && visionAgeMs <= 1000;

        for (Motor m : simMotors) m.temp += (m.target - m.temp) * 0.05 + rand(-0.08, 0.08);
        List<Motor> online = simMotors.stream().filter(m -> !simOffline.contains(m.dev.id()))
                .sorted((a, b) -> Double.compare(b.temp, a.temp)).toList();
        motorCount = online.size();
        maxTempC = online.isEmpty() ? 0 : online.get(0).temp;
        hottestLabel = online.isEmpty() ? "" : online.get(0).dev.label();
        topTempLines = online.stream().limit(3).map(m -> f("%-14s %5.1f °C", m.dev.name(), m.temp)).toList();
    }

    private void ambientChatter(long now) {
        if (now < nextAmbientMs) return;
        nextAmbientMs = now + (long) rand(7000, 14000);
        String msg = switch (rng.nextInt(6)) {
            case 0 -> simVisionAlive ? f("Vision: AprilTag ID %d acquired — ambiguity %.2f", new int[]{3, 4, 7, 8, 12, 15}[rng.nextInt(6)], rand(0.03, 0.15)) : null;
            case 1 -> f("PDH: total current %.1f A (robot disabled)", rand(2.1, 4.8));
            case 2 -> f("NT4: %d topics live, 0 dropped updates", 176 + rng.nextInt(14));
            case 3 -> "Driver Station: robot DISABLED · pit mode · FMS not attached";
            case 4 -> f("DataLog: wpilog segment flushed (%.1f MB)", rand(1.2, 3.4));
            default -> f("roboRIO: CPU %.0f%% · RAM %.0f%% · CAN util %.0f%%", rand(18, 31), rand(41, 52), canUtil);
        };
        if (msg != null) log(Level.INFO, msg);
    }

    // ------------------------------------------------------------------ readiness checks

    private List<CheckResult> buildChecks() {
        List<CheckResult> out = List.of(checkBattery(), checkCan(), checkGyro(), checkVision(), checkAuto(), checkThermals());
        if (hasData && mode != ConnectionMode.DEMO && preMatchAgeSec > STALE_SECONDS) {
            String note = f("Paused while robot enabled — last check %.0f s ago", preMatchAgeSec);
            out = out.stream().map(c -> c.id().equals("battery") ? c : withNote(c, note)).toList();
        }
        return out;
    }

    private void evaluate(long now) {
        List<CheckResult> out = buildChecks();
        checks = out;
        if (!hasData) return; // no transition logging while we have nothing to compare

        int fail = 0;
        int warn = 0;
        List<String> failing = new ArrayList<>();
        for (CheckResult c : out) {
            Status prev = prevStatus.put(c.id(), c.status());
            if (prev != null && prev != c.status()) {
                log(c.status() == Status.FAIL ? Level.CRITICAL : c.status() == Status.WARN ? Level.WARN : Level.INFO, c.logMessage());
            }
            if (c.status() == Status.FAIL) { fail++; failing.add(c.title()); }
            if (c.status() == Status.WARN) warn++;
        }

        boolean ready = fail == 0;
        if (prevReady == null || prevReady != ready) {
            if (ready) {
                log(Level.INFO, f("Pre-match check passed — %d/%d systems GO%s", out.size() - warn, out.size(),
                        warn > 0 ? f(" (%d warning%s)", warn, warn > 1 ? "s" : "") : ""));
            } else {
                log(Level.WARN, f("Readiness changed to NO-GO — %d fault%s: %s", fail, fail > 1 ? "s" : "", String.join(", ", failing)));
            }
            prevReady = ready;
        }
    }

    private CheckResult noData(String id, String title, String subtitle, String rule, String topic) {
        return new CheckResult(id, title, subtitle, rule, topic, Status.FAIL, "NO DATA", "", List.of(noDataReason), "");
    }

    private static CheckResult withNote(CheckResult c, String note) {
        List<String> d = new ArrayList<>(c.details());
        d.add(note);
        return new CheckResult(c.id(), c.title(), c.subtitle(), c.rule(), c.ntTopic(), c.status(), c.value(), c.unit(), d, c.logMessage());
    }

    private CheckResult checkBattery() {
        String id = "battery", title = "BATTERY VOLTAGE", sub = "PDH · bus voltage", rule = "PASS >= 12.50 V";
        String topic = "/Overthrow/PreMatch/Battery/Voltage";
        if (mode != ConnectionMode.DEMO && (!linkConnected || !batteryKnown)) return noData(id, title, sub, rule, topic);
        Status st = battery >= MIN_MATCH_VOLTAGE ? Status.PASS : Status.FAIL;
        List<String> d = List.of(
                f("Session min %.2f V  ·  Brownouts %d", batteryMin, brownouts),
                st == Status.PASS ? f("Headroom +%.2f V over match minimum", battery - MIN_MATCH_VOLTAGE)
                                  : f("%.2f V below minimum — swap battery", MIN_MATCH_VOLTAGE - battery));
        return new CheckResult(id, title, sub, rule, topic, st, f("%.2f", battery), "V", d,
                st == Status.FAIL ? f("Battery at %.2fV — below 12.50V match minimum", battery)
                                  : f("Battery voltage back in range (%.2fV)", battery));
    }

    private CheckResult checkCan() {
        String id = "can", title = "CAN BUS HEALTH", sub = "Registered devices · connection", topic = "/Overthrow/PreMatch/CAN/OK";
        String rule = canExpected > 0 ? f("PASS = %d / %d online", canExpected, canExpected) : "PASS = all registered devices online";
        if (!hasData) return noData(id, title, sub, rule, topic);
        int online = canExpected - canMissing.size();
        if (canExpected == 0) {
            return new CheckResult(id, title, sub, rule, topic, Status.WARN, "0 / 0", "DEVICES",
                    List.of("No devices registered with OverthrowDiagnostics"), "CAN check has no registered devices");
        }
        Status st = canMissing.isEmpty() ? Status.PASS : Status.FAIL;
        List<String> d = new ArrayList<>();
        if (canMissing.isEmpty()) {
            d.add(f("Bus utilization %.0f%%", canUtil));
            d.add("All registered devices responding");
        } else {
            canMissing.stream().limit(3).forEach(x -> d.add("[X] " + x));
            if (canMissing.size() > 3) d.add("+ " + (canMissing.size() - 3) + " more not responding");
        }
        return new CheckResult(id, title, sub, rule, topic, st, f("%d / %d", online, canExpected), "DEVICES", d,
                st == Status.FAIL ? f("CAN Bus: %d device%s not responding — %s", canMissing.size(), canMissing.size() > 1 ? "s" : "",
                        String.join(", ", canMissing))
                                  : f("CAN Bus healthy — %d/%d devices online", online, canExpected));
    }

    private CheckResult checkGyro() {
        String id = "gyro", title = "PIGEON2 GYRO", sub = "Heading source", rule = "PASS = connected", topic = "/Overthrow/PreMatch/Gyro/OK";
        if (!hasData) return noData(id, title, sub, rule, topic);
        if (!gyroRegistered) {
            return new CheckResult(id, title, sub, rule, topic, Status.FAIL, "NOT SET UP", "",
                    List.of("Call registerPigeon2(...) on OverthrowDiagnostics"), "Gyro check not set up on the robot");
        }
        List<String> d = gyroConnected
                ? (Double.isFinite(gyroYaw)
                        ? List.of(f("Yaw %.2f°  ·  Drift %+.3f°/s", gyroYaw, gyroRate), "Calibrated: YES")
                        : List.of("Pigeon2 responding on CAN"))
                : List.of("No CAN frames from the Pigeon2", "Field-relative drive unavailable");
        return new CheckResult(id, title, sub, rule, topic, gyroConnected ? Status.PASS : Status.FAIL,
                gyroConnected ? "ONLINE" : "OFFLINE", "", d,
                gyroConnected ? "Pigeon2 gyro back online — re-zero heading before match"
                              : "Pigeon2 gyro lost on CAN — field-relative drive unavailable");
    }

    private CheckResult checkVision() {
        String id = "vision", title = "VISION COPROCESSOR", sub = "Coprocessor heartbeat", rule = "PASS = heartbeat < 1 s";
        String topic = "/Overthrow/PreMatch/Vision/OK";
        if (!hasData) return noData(id, title, sub, rule, topic);
        if (!visionConfigured) {
            return new CheckResult(id, title, sub, rule, topic, Status.FAIL, "NOT SET UP", "",
                    List.of("Call setVisionHeartbeatTopic(...) on OverthrowDiagnostics"), "Vision check not set up on the robot");
        }
        String ageTxt = visionAgeMs < 0 ? "n/a" : visionAgeMs < 1000 ? f("%.0f ms", visionAgeMs) : f("%.1f s", visionAgeMs / 1000.0);
        List<String> d = new ArrayList<>();
        d.add(heartbeatCount >= 0 ? f("Heartbeat #%d  ·  last seen %s ago", heartbeatCount, ageTxt) : "Heartbeat last seen " + ageTxt + " ago");
        if (!visionOk) d.add("Coprocessor unreachable — check Ethernet / power");
        else if (Double.isFinite(visionLatencyMs)) d.add(f("Latency %.0f ms  ·  AprilTags in view %d", visionLatencyMs, visionTags));
        String value = !visionOk ? "NO SIGNAL" : Double.isFinite(visionFps) ? f("%.0f", visionFps) : "LIVE";
        return new CheckResult(id, title, sub, rule, topic, visionOk ? Status.PASS : Status.FAIL, value,
                visionOk && Double.isFinite(visionFps) ? "FPS" : "", d,
                visionOk ? "Vision coprocessor heartbeat restored"
                         : "Vision coprocessor heartbeat lost — coprocessor not responding, check Ethernet and power");
    }

    private CheckResult checkAuto() {
        String id = "auto", title = "AUTO ROUTINE SELECTED", sub = "Auto chooser selection", rule = "FAIL if \"None\"";
        String topic = "/Overthrow/PreMatch/Auto/Selected";
        if (!hasData) return noData(id, title, sub, rule, topic);
        boolean none = NO_AUTO_NAMES.contains(autoRoutine.trim().toLowerCase(Locale.ROOT));
        List<String> d = none ? List.of("Robot will sit idle for the entire AUTO period")
                              : List.of(mode == ConnectionMode.DEMO ? "Alliance BLUE  ·  path files verified" : "Reported by the robot's auto chooser");
        return new CheckResult(id, title, sub, rule, topic, none ? Status.FAIL : Status.PASS,
                none ? "NONE" : autoRoutine, "", d,
                none ? "No autonomous routine selected — robot will sit idle during AUTO" : "Auto routine set: \"" + autoRoutine + "\"");
    }

    private CheckResult checkThermals() {
        String id = "thermal", title = "MAX MOTOR TEMP", rule = "WARN > 50 °C  ·  FAIL >= 70 °C";
        String sub = "Hottest of " + motorCount + " motors", topic = "/Overthrow/PreMatch/Thermal/MaxTempC";
        if (!hasData) return noData(id, title, "Hottest motor", rule, topic);
        if (motorCount == 0) {
            return new CheckResult(id, title, sub, rule, topic, Status.WARN, "--", "°C",
                    List.of("No motor temperatures reported"), "No motor temperatures reported by the robot");
        }
        Status st = maxTempC >= TEMP_FAIL_C ? Status.FAIL : maxTempC > TEMP_WARN_C ? Status.WARN : Status.PASS;
        return new CheckResult(id, title, sub, rule, topic, st, f("%.1f", maxTempC), "°C", topTempLines,
                st == Status.FAIL ? f("%s at %.1f°C — thermal limit, let motors cool before match", hottestLabel, maxTempC)
                : st == Status.WARN ? f("%s temp reached %.1f°C", hottestLabel, maxTempC)
                : f("Motor thermals back to nominal (max %.1f°C)", maxTempC));
    }

    // ------------------------------------------------------------------ auto routine (demo only)

    public String getAutoRoutine() { return autoRoutine; }

    public void setAutoRoutine(String routine) {
        if (mode != ConnectionMode.DEMO || routine == null || routine.equals(autoRoutine)) return;
        String prev = autoRoutine;
        autoRoutine = routine;
        if (!"None".equals(prev) && !"None".equals(routine)) {
            log(Level.INFO, "Auto routine changed: \"" + prev + "\" -> \"" + routine + "\"");
        }
        evaluate(System.currentTimeMillis());
        fireUpdated();
    }

    // ------------------------------------------------------------------ tuning

    public boolean isTuningEnabled() { return tuningEnabled; }

    public void setTuningEnabled(boolean on) {
        if (on == tuningEnabled) return;
        tuningEnabled = on;
        if (link != null) link.setArmed(on);
        if (on) log(Level.WARN, "Tuning mode ENABLED — live overrides armed by pit operator");
        else log(Level.INFO, "Tuning mode locked — all tuning controls are read-only");
    }

    /** Why a push would be refused right now, or null if pushing is allowed. */
    public String getTuningBlockReason() {
        if (!tuningEnabled) return "Tuning mode is locked";
        if (mode == ConnectionMode.DEMO) return null;
        if (link == null || !linkConnected) return "Robot not connected";
        if (!robotHasTuningGate) return "Robot is not running OverthrowTunable (no /Overthrow/Tuning/Locked topic)";
        if (robotTuningLocked) {
            if (robotLockReason.equals("Not armed in Overthrow") || robotLockReason.equals("Overthrow heartbeat lost")) {
                return "Waiting for robot to unlock…";
            }
            return "Robot locked tuning: " + robotLockReason;
        }
        return null;
    }

    /** Value currently on the robot (last applied). */
    public double getRobotValue(TuningParam p) { return robotTuning.get(p); }

    /** Sends staged values to the robot. Returns how many values actually changed. */
    public int pushTuning(Map<TuningParam, Double> staged) {
        String blocked = getTuningBlockReason();
        if (blocked != null) {
            log(Level.WARN, "Push rejected — " + blocked);
            return 0;
        }
        int changed = 0;
        for (TuningParam p : TUNING_PARAMS) {
            Double v = staged.get(p);
            if (v != null && setRobotValue(p, p.snap(v), "Tuning push")) changed++;
        }
        if (changed == 0) log(Level.INFO, "Push to Robot: no changes — robot already has these values");
        return changed;
    }

    /** Restores every tuning value to its default (the robot's default when it publishes one). */
    public int resetTuningDefaults() {
        String blocked = getTuningBlockReason();
        if (blocked != null) {
            log(Level.WARN, "Reset rejected — " + blocked);
            return 0;
        }
        int changed = 0;
        for (TuningParam p : TUNING_PARAMS) {
            if (setRobotValue(p, robotDefaults.get(p), "Tuning reset to default")) changed++;
        }
        if (changed == 0) log(Level.INFO, "Reset Defaults: robot already at default values");
        return changed;
    }

    private boolean setRobotValue(TuningParam p, double value, String verb) {
        double old = robotTuning.get(p);
        if (p.format(old).equals(p.format(value))) return false;
        if (link != null) link.publishTuning(p.ntTopic(), value);
        robotTuning.put(p, value); // optimistic; the next poll shows what the robot actually applied
        log(Level.INFO, f("%s: %s %s %s -> %s%s  (%s)", verb, p.group(), p.label(), p.format(old), p.format(value),
                p.unit().isEmpty() ? "" : " " + p.unit(), p.ntTopic()));
        return true;
    }

    // ------------------------------------------------------------------ log

    public void log(Level level, String message) {
        LogEntry e = new LogEntry(System.currentTimeMillis() - startMs, level, message);
        log.add(e);
        if (log.size() > MAX_LOG) log.remove(0);
        for (Listener l : listeners) l.logEntryAdded(e);
    }

    public void clearLog() {
        int n = log.size();
        log.clear();
        for (Listener l : listeners) l.logCleared();
        log(Level.INFO, "Log cleared by operator (" + n + " events discarded)");
    }

    public List<LogEntry> getLog() { return Collections.unmodifiableList(log); }

    public long countLog(Level level) { return log.stream().filter(e -> e.level() == level).count(); }

    /** Plain-text session summary for the "Export Summary (.txt)" button. */
    public String buildSummary() {
        StringBuilder sb = new StringBuilder();
        String nl = System.lineSeparator();
        String rule = "=".repeat(72);
        sb.append(rule).append(nl)
          .append(" OVERTHROW // TEAM 10014 \"REBELLION\" — BLACKBOX SESSION SUMMARY").append(nl)
          .append(rule).append(nl)
          .append(" Generated   : ").append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).append(nl)
          .append(" Mode        : ").append(mode).append(nl)
          .append(" Source      : ").append(mode == ConnectionMode.DEMO ? "SIMULATED TELEMETRY (demo scenarios)"
                  : "NT4 " + (linkConnected ? linkAddress : "(not connected)")).append(nl)
          .append(" Session     : ").append(formatElapsed(getElapsedMs())).append(nl);
        if (mode == ConnectionMode.DEMO) sb.append(" Scenario    : ").append(scenario).append(nl);
        sb.append(" Readiness   : ").append(isReady() ? "GO — READY FOR MATCH" : "NO-GO").append(nl);
        if (robotAllSystemsGo != null) sb.append(" Robot says  : ALL_SYSTEMS_GO = ").append(robotAllSystemsGo).append(nl);
        sb.append(nl);

        sb.append("---- PRE-MATCH SNAPSHOT ----").append(nl);
        for (CheckResult c : checks) {
            sb.append(f("  %-22s %-5s %s %s", c.title(), c.status(), c.value(), c.unit()).stripTrailing()).append(nl);
        }
        sb.append(f("  Battery session min    %.2f V  ·  brownouts: %d", batteryMin, brownouts)).append(nl).append(nl);

        sb.append("---- TUNING VALUES ON ROBOT ----").append(nl);
        for (TuningParam p : TUNING_PARAMS) {
            sb.append(f("  %-40s %s", p.ntTopic(), p.format(robotTuning.get(p)))).append(nl);
        }
        sb.append(nl);

        long crit = countLog(Level.CRITICAL);
        long warn = countLog(Level.WARN);
        sb.append("---- EVENT COUNTS ----").append(nl)
          .append(f("  CRITICAL: %d   WARN: %d   INFO: %d   TOTAL: %d", crit, warn, log.size() - crit - warn, log.size()))
          .append(nl).append(nl);

        sb.append("---- CRITICAL EVENTS ----").append(nl);
        if (crit == 0) sb.append("  (none)").append(nl);
        log.stream().filter(e -> e.level() == Level.CRITICAL).forEach(e -> sb.append("  ").append(e.format()).append(nl));
        sb.append(nl).append("---- FULL EVENT LOG ----").append(nl);
        for (LogEntry e : log) sb.append(e.format()).append(nl);
        return sb.toString();
    }

    // ------------------------------------------------------------------ getters

    public List<CheckResult> getChecks() { return checks; }

    public boolean isReady() { return checks.stream().noneMatch(c -> c.status() == Status.FAIL); }

    /** Robot's own ALL_SYSTEMS_GO verdict, or null in demo mode / before data arrives. */
    public Boolean getRobotAllSystemsGo() { return hasData ? robotAllSystemsGo : null; }

    public double getBatteryVoltage() { return battery; }

    public List<Double> getBatteryHistory() { return new ArrayList<>(batteryHistory); }

    public long getElapsedMs() { return System.currentTimeMillis() - startMs; }

    // ------------------------------------------------------------------ helpers

    public static String formatElapsed(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long x = s % 60;
        return h > 0 ? String.format("%02d:%02d:%02d", h, m, x) : String.format("%02d:%02d", m, x);
    }

    /** Parses "real" / "sim" / "demo" (e.g. from {@code --mode=real}); null if unrecognized. */
    public static ConnectionMode parseMode(String s) {
        if (s == null) return null;
        return switch (s.trim().toLowerCase(Locale.ROOT)) {
            case "real", "robot", "real_robot" -> ConnectionMode.REAL_ROBOT;
            case "sim", "simulation", "localhost" -> ConnectionMode.SIMULATION;
            case "demo", "offline" -> ConnectionMode.DEMO;
            default -> null;
        };
    }

    private void pushBatteryHistory() {
        batteryHistory.addLast(battery);
        while (batteryHistory.size() > BATTERY_HISTORY_SIZE) batteryHistory.removeFirst();
    }

    private void fireUpdated() {
        for (Listener l : listeners) l.telemetryUpdated();
    }

    private Motor simMotor(int canId) {
        return simMotors.stream().filter(m -> m.dev.id() == canId).findFirst().orElseThrow();
    }

    private double rand(double a, double b) { return a + rng.nextDouble() * (b - a); }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }

    private static String f(String fmt, Object... args) { return String.format(Locale.US, fmt, args); }
}
