package com.team10014.overthrow;

import edu.wpi.first.networktables.BooleanPublisher;
import edu.wpi.first.networktables.BooleanSubscriber;
import edu.wpi.first.networktables.ConnectionInfo;
import edu.wpi.first.networktables.DoubleArraySubscriber;
import edu.wpi.first.networktables.DoublePublisher;
import edu.wpi.first.networktables.DoubleSubscriber;
import edu.wpi.first.networktables.IntegerSubscriber;
import edu.wpi.first.networktables.MultiSubscriber;
import edu.wpi.first.networktables.NetworkTableInstance;
import edu.wpi.first.networktables.NetworkTablesJNI;
import edu.wpi.first.networktables.PubSubOption;
import edu.wpi.first.networktables.StringArraySubscriber;
import edu.wpi.first.networktables.StringSubscriber;
import edu.wpi.first.networktables.Subscriber;
import edu.wpi.first.networktables.Topic;
import edu.wpi.first.net.WPINetJNI;
import edu.wpi.first.util.WPIUtilJNI;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * NT4 client for Overthrow. Owns its own {@link NetworkTableInstance}. Every call is non-blocking
 * (NT subscribers return cached values), so {@link TelemetryModel} can poll it from the Swing timer.
 *
 * <p>Topic names mirror {@code frc.robot.overthrow.OverthrowKeys} on the robot.
 */
final class NtRobotLink implements AutoCloseable {

    static final int TEAM_NUMBER = 10014;
    static final String SIM_HOST = "127.0.0.1";

    private static final String PM = "/Overthrow/PreMatch/";
    private static final String TUNING_GATE = "/Overthrow/Tuning/";
    private static final String TUNING_ROOT = "/Tuning/";
    private static final String AK = "/AdvantageKit/";
    private static final String AK_APPLIED = AK + "RealOutputs/Overthrow/Tuning/Applied/";

    /** Everything the model needs from the robot, read in one go. */
    record Snapshot(
            boolean hasPreMatch, double preMatchAgeSec, boolean allSystemsGo,
            boolean hasBattery, double batteryVolts, boolean brownedOut,
            long canOnline, long canExpected, String[] canMissing, double canUtilization,
            boolean gyroRegistered, boolean gyroConnected,
            double maxTempC, String hottest, String[] topNames, double[] topTempsC, long motorCount,
            boolean visionConfigured, boolean visionOk, double visionAgeMs,
            String autoSelected,
            boolean hasTuningGate, boolean tuningLocked, String tuningLockReason,
            boolean hasDriverStation, boolean fmsAttached, boolean dsEnabled) { }

    private final NetworkTableInstance inst;

    // /Overthrow/PreMatch
    private final BooleanSubscriber allGo;
    private final DoubleSubscriber timestamp;
    private final DoubleSubscriber batteryVolts;
    private final IntegerSubscriber canOnline;
    private final IntegerSubscriber canExpected;
    private final StringArraySubscriber canMissing;
    private final DoubleSubscriber canUtil;
    private final BooleanSubscriber gyroRegistered;
    private final BooleanSubscriber gyroConnected;
    private final DoubleSubscriber maxTemp;
    private final StringSubscriber hottest;
    private final StringArraySubscriber topNames;
    private final DoubleArraySubscriber topTemps;
    private final IntegerSubscriber motorCount;
    private final BooleanSubscriber visionConfigured;
    private final BooleanSubscriber visionOk;
    private final DoubleSubscriber visionAge;
    private final StringSubscriber autoSelected;

    // /Overthrow/BlackBox
    private final StringSubscriber blackBox;

    // /Overthrow/Tuning gate
    private final BooleanSubscriber tuningLocked;
    private final StringSubscriber tuningLockReason;
    private final BooleanPublisher armed;
    private final DoublePublisher heartbeat;
    private double heartbeatCount;

    // AdvantageKit
    private final MultiSubscriber topicListing; // topic names only, so describeRobotTopics() sees everything
    private final DoubleSubscriber akBattery;
    private final BooleanSubscriber akBrownedOut;
    private final BooleanSubscriber akFms;
    private final BooleanSubscriber akEnabled;

    // Tuning values, keyed by full topic (e.g. /Tuning/Swerve/Drive/kP)
    private final Map<String, DoubleSubscriber> tuningValues = new HashMap<>();
    private final Map<String, DoubleSubscriber> appliedValues = new HashMap<>();
    private final Map<String, DoubleSubscriber> defaultValues = new HashMap<>();
    private final Map<String, DoublePublisher> tuningPublishers = new HashMap<>();

    /**
     * @param simulation true for a WPILib simulation on this computer, false for the real robot
     * @param tuningTopics full topics of the tunables shown in the [TUNING] tab
     * @throws UnsatisfiedLinkError if the ntcore native libraries are not on java.library.path
     */
    NtRobotLink(boolean simulation, List<String> tuningTopics) {
        NativeLibs.ensureLoaded();
        inst = NetworkTableInstance.create();

        allGo = inst.getBooleanTopic(PM + "ALL_SYSTEMS_GO").subscribe(false);
        timestamp = inst.getDoubleTopic(PM + "Timestamp").subscribe(0);
        batteryVolts = inst.getDoubleTopic(PM + "Battery/Voltage").subscribe(0);
        canOnline = inst.getIntegerTopic(PM + "CAN/Online").subscribe(0);
        canExpected = inst.getIntegerTopic(PM + "CAN/Expected").subscribe(0);
        canMissing = inst.getStringArrayTopic(PM + "CAN/Missing").subscribe(new String[0]);
        canUtil = inst.getDoubleTopic(PM + "CAN/Utilization").subscribe(0);
        gyroRegistered = inst.getBooleanTopic(PM + "Gyro/Registered").subscribe(false);
        gyroConnected = inst.getBooleanTopic(PM + "Gyro/Connected").subscribe(false);
        maxTemp = inst.getDoubleTopic(PM + "Thermal/MaxTempC").subscribe(0);
        hottest = inst.getStringTopic(PM + "Thermal/Hottest").subscribe("");
        topNames = inst.getStringArrayTopic(PM + "Thermal/TopNames").subscribe(new String[0]);
        topTemps = inst.getDoubleArrayTopic(PM + "Thermal/TopTempsC").subscribe(new double[0]);
        motorCount = inst.getIntegerTopic(PM + "Thermal/MotorCount").subscribe(0);
        visionConfigured = inst.getBooleanTopic(PM + "Vision/Configured").subscribe(false);
        visionOk = inst.getBooleanTopic(PM + "Vision/OK").subscribe(false);
        visionAge = inst.getDoubleTopic(PM + "Vision/HeartbeatAgeMs").subscribe(-1);
        autoSelected = inst.getStringTopic(PM + "Auto/Selected").subscribe("");

        // sendAll + a poll queue so we receive every BlackBox line, not just the latest one per flush.
        blackBox = inst.getStringTopic("/Overthrow/BlackBox/LatestFault").subscribe("",
                PubSubOption.sendAll(true), PubSubOption.keepDuplicates(true), PubSubOption.pollStorage(256));

        tuningLocked = inst.getBooleanTopic(TUNING_GATE + "Locked").subscribe(true);
        tuningLockReason = inst.getStringTopic(TUNING_GATE + "LockReason").subscribe("");
        armed = inst.getBooleanTopic(TUNING_GATE + "Armed").publish();
        armed.set(false);
        heartbeat = inst.getDoubleTopic(TUNING_GATE + "Heartbeat").publish();

        topicListing = new MultiSubscriber(inst, new String[] {"/"}, PubSubOption.topicsOnly(true));
        akBattery = inst.getDoubleTopic(AK + "SystemStats/BatteryVoltage").subscribe(0);
        akBrownedOut = inst.getBooleanTopic(AK + "SystemStats/BrownedOut").subscribe(false);
        akFms = inst.getBooleanTopic(AK + "DriverStation/FMSAttached").subscribe(false);
        akEnabled = inst.getBooleanTopic(AK + "DriverStation/Enabled").subscribe(false);

        for (String topic : tuningTopics) {
            String key = topic.startsWith(TUNING_ROOT) ? topic.substring(TUNING_ROOT.length()) : topic;
            tuningValues.put(topic, inst.getDoubleTopic(topic).subscribe(Double.NaN));
            appliedValues.put(topic, inst.getDoubleTopic(AK_APPLIED + key).subscribe(Double.NaN));
            defaultValues.put(topic, inst.getDoubleTopic(TUNING_GATE + "Default/" + key).subscribe(Double.NaN));
        }

        inst.startClient4("Overthrow-" + TEAM_NUMBER);
        if (simulation) {
            inst.setServer(SIM_HOST, NetworkTableInstance.kDefaultPort4);
        } else {
            // Tries 10.100.14.2, roboRIO-10014-FRC.local, 172.22.11.2 (USB) and friends...
            inst.setServerTeam(TEAM_NUMBER, NetworkTableInstance.kDefaultPort4);
            // ...and also asks a running Driver Station for the robot's actual IP.
            inst.startDSClient();
        }
    }

    boolean isConnected() { return inst.isConnected(); }

    /** "10.100.14.2:5810" style address of the server we are connected to, or "". */
    String serverAddress() {
        ConnectionInfo[] c = inst.getConnections();
        return c.length == 0 ? "" : c[0].remote_ip + ":" + c[0].remote_port;
    }

    Snapshot read() {
        boolean hasPreMatch = allGo.exists() && timestamp.exists();
        boolean hasBattery = akBattery.exists() || batteryVolts.exists();
        double battery = akBattery.exists() ? akBattery.get() : batteryVolts.get(); // AdvantageKit keeps updating while enabled
        return new Snapshot(
                hasPreMatch, ageSeconds(timestamp), allGo.get(),
                hasBattery, battery, akBrownedOut.get(),
                canOnline.get(), canExpected.get(), canMissing.get(), canUtil.get(),
                gyroRegistered.get(), gyroConnected.get(),
                maxTemp.get(), hottest.get(), topNames.get(), topTemps.get(), motorCount.get(),
                visionConfigured.get(), visionOk.get(), visionAge.get(),
                autoSelected.get(),
                tuningLocked.exists(), tuningLocked.get(), tuningLockReason.get(),
                akFms.exists(), akFms.get(), akEnabled.get());
    }

    /**
     * One-line description of what the robot publishes, for the "connected but no Overthrow data" case,
     * e.g. "the robot publishes 15 topics: no /Overthrow, no /AdvantageKit (top level: FMSInfo, LiveWindow)".
     */
    String describeRobotTopics() {
        Topic[] topics = inst.getTopics();
        java.util.TreeSet<String> roots = new java.util.TreeSet<>();
        boolean overthrow = false;
        boolean advantageKit = false;
        for (Topic t : topics) {
            String name = t.getName();
            // Ignore the topics this app publishes itself.
            if (name.startsWith(TUNING_GATE + "Armed") || name.startsWith(TUNING_GATE + "Heartbeat") || tuningPublishers.containsKey(name)) continue;
            overthrow |= name.startsWith("/Overthrow/");
            advantageKit |= name.startsWith(AK);
            String[] parts = name.split("/");
            if (parts.length > 1 && !parts[1].isEmpty()) roots.add(parts[1]);
        }
        return "the robot publishes " + topics.length + " topics: "
                + (overthrow ? "some /Overthrow" : "no /Overthrow") + ", "
                + (advantageKit ? "AdvantageKit present" : "no /AdvantageKit")
                + " (top level: " + String.join(", ", roots) + ")";
    }

    /** All BlackBox lines received since the last call, oldest first. */
    String[] pollBlackBox() { return blackBox.readQueueValues(); }

    /** Value the robot is actually using: AdvantageKit "Applied" output, else the /Tuning topic, else NaN. */
    double robotTuningValue(String topic) {
        DoubleSubscriber applied = appliedValues.get(topic);
        if (applied != null && applied.exists()) return applied.get();
        DoubleSubscriber value = tuningValues.get(topic);
        return value != null && value.exists() ? value.get() : Double.NaN;
    }

    /** Default published by the robot's OverthrowTunable, or NaN. */
    double robotDefault(String topic) {
        DoubleSubscriber d = defaultValues.get(topic);
        return d != null && d.exists() ? d.get() : Double.NaN;
    }

    void publishTuning(String topic, double value) {
        tuningPublishers.computeIfAbsent(topic, t -> inst.getDoubleTopic(t).publish()).set(value);
    }

    /** Arm/disarm robot-side tuning. While armed, call {@link #beat()} regularly or the robot re-locks. */
    void setArmed(boolean on) { armed.set(on); }

    void beat() { heartbeat.set(++heartbeatCount); }

    @Override
    public void close() {
        armed.set(false);
        inst.flush();
        inst.close();
    }

    private static double ageSeconds(Subscriber s) {
        long lastChange = s.getLastChange();
        return lastChange == 0 ? Double.POSITIVE_INFINITY : (NetworkTablesJNI.now() - lastChange) / 1e6;
    }

    /**
     * Loads ntcore's native libraries, however the app was launched (gradlew run, installDist,
     * VS Code's Run button, or plain java).
     *
     * <p>Since WPILib 2025 the JNI classes only call {@code System.loadLibrary} and exit the JVM if that
     * fails, so we switch that off and load the libraries ourselves, by absolute path, base libraries
     * first. We search java.library.path, build/natives, and lib/natives next to the jar. If they
     * aren't in any of those, we unpack them from the WPILib installer's offline Maven repo into
     * %LOCALAPPDATA%\Overthrow. Throws {@link UnsatisfiedLinkError} if they can't be found at all.
     */
    static final class NativeLibs {
        static final String WPILIB_VERSION = "2026.2.1"; // must match build.gradle
        private static final List<String> LIBS = List.of("wpiutil", "wpinet", "ntcore", "wpiutiljni", "wpinetjni", "ntcorejni");
        private static boolean loaded;

        private NativeLibs() { }

        static synchronized void ensureLoaded() {
            if (loaded) return;
            NetworkTablesJNI.Helper.setExtractOnStaticLoad(false);
            WPIUtilJNI.Helper.setExtractOnStaticLoad(false);
            WPINetJNI.Helper.setExtractOnStaticLoad(false);

            Path dir = findNativeDir();
            if (dir == null) dir = extractFromWpilibInstall();
            if (dir == null) {
                throw new UnsatisfiedLinkError("ntcore native libraries not found (looked in java.library.path, build/natives, "
                        + "lib/natives and the WPILib " + WPILIB_VERSION + " install). Run 'gradlew run' once to create build/natives.");
            }
            for (String lib : LIBS) System.load(dir.resolve(System.mapLibraryName(lib)).toAbsolutePath().toString());
            loaded = true;
        }

        private static Path findNativeDir() {
            List<Path> candidates = new ArrayList<>();
            for (String p : System.getProperty("java.library.path", "").split(java.io.File.pathSeparator)) {
                if (!p.isBlank()) candidates.add(Paths.get(p));
            }
            candidates.add(Paths.get(System.getProperty("user.dir"), "build", "natives"));
            try {
                Path code = Paths.get(NtRobotLink.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                Path base = Files.isDirectory(code) ? code : code.getParent(); // classes dir, or lib/ holding the jar
                candidates.add(base.resolve("natives"));
                for (Path up = base; up != null; up = up.getParent()) candidates.add(up.resolve("build").resolve("natives"));
            } catch (Exception ignored) {
                // no code source (unusual); the other candidates still apply
            }
            for (Path c : candidates) {
                if (LIBS.stream().allMatch(lib -> Files.isRegularFile(c.resolve(System.mapLibraryName(lib))))) return c;
            }
            return null;
        }

        /** Windows only: unpack the DLLs from C:\Users\Public\wpilib\2026\maven (installed by the WPILib installer). */
        private static Path extractFromWpilibInstall() {
            if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) return null;
            Path maven = Paths.get("C:/Users/Public/wpilib/2026/maven/edu/wpi/first");
            String local = System.getenv("LOCALAPPDATA");
            Path out = Paths.get(local != null ? local : System.getProperty("user.home"), "Overthrow", "natives", WPILIB_VERSION);
            try {
                Files.createDirectories(out);
                for (String module : List.of("wpiutil", "wpinet", "ntcore")) {
                    Path zip = maven.resolve(module).resolve(module + "-cpp").resolve(WPILIB_VERSION)
                            .resolve(module + "-cpp-" + WPILIB_VERSION + "-windowsx86-64.zip");
                    if (!Files.isRegularFile(zip)) return null;
                    try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
                        for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                            String name = e.getName();
                            if (name.startsWith("windows/x86-64/shared/") && name.endsWith(".dll")) {
                                Path target = out.resolve(name.substring(name.lastIndexOf('/') + 1));
                                if (!Files.isRegularFile(target)) Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                            }
                        }
                    }
                }
            } catch (IOException e) {
                return null;
            }
            return findIn(out);
        }

        private static Path findIn(Path dir) {
            return LIBS.stream().allMatch(lib -> Files.isRegularFile(dir.resolve(System.mapLibraryName(lib)))) ? dir : null;
        }
    }
}
