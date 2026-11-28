// REBELLION 10014

package frc.robot.overthrow;

import com.ctre.phoenix6.BaseStatusSignal;
import com.ctre.phoenix6.StatusSignal;
import com.ctre.phoenix6.hardware.CANcoder;
import com.ctre.phoenix6.hardware.Pigeon2;
import com.ctre.phoenix6.hardware.TalonFX;
import edu.wpi.first.hal.can.CANStatus;
import edu.wpi.first.networktables.GenericSubscriber;
import edu.wpi.first.networktables.NetworkTable;
import edu.wpi.first.networktables.NetworkTableEntry;
import edu.wpi.first.networktables.NetworkTableInstance;
import edu.wpi.first.networktables.NetworkTablesJNI;
import edu.wpi.first.wpilibj.RobotController;
import edu.wpi.first.wpilibj.Timer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import org.littletonrobotics.junction.Logger;

/**
 * Pre-match readiness checks for the Overthrow pit console.
 *
 * <p>Call {@link #periodic()} from {@code disabledPeriodic()}. It throttles itself to 5 Hz and only
 * uses non-blocking reads (cached Phoenix 6 status signals, HAL calls, NT subscribers), so it never
 * stalls the loop or adds CAN traffic beyond one 4 Hz fault/temperature frame per registered device.
 *
 * <p>Results are published to {@code /Overthrow/PreMatch/...} for the desktop app and recorded with
 * AdvantageKit under {@code Overthrow/PreMatch/...}.
 *
 * <pre>
 * /Overthrow/PreMatch/ALL_SYSTEMS_GO          boolean   master GO / NO-GO
 * /Overthrow/PreMatch/Battery/{OK,Voltage}
 * /Overthrow/PreMatch/CAN/{OK,Online,Expected,Missing[],Utilization,BusOffCount}
 * /Overthrow/PreMatch/Gyro/{OK,Registered,Connected}
 * /Overthrow/PreMatch/Thermal/{OK,Warn,MaxTempC,Hottest,TopNames[],TopTempsC[],MotorCount}
 * /Overthrow/PreMatch/Vision/{OK,Configured,HeartbeatAgeMs}
 * /Overthrow/PreMatch/Auto/{OK,Selected}
 * /Overthrow/PreMatch/Timestamp               FPGA seconds of the last evaluation
 * </pre>
 *
 * <p>Diagnostics read some values straight from NetworkTables (vision heartbeat), which are not
 * AdvantageKit inputs. That is fine for a pit tool, but the published results are not meaningful in
 * log replay.
 */
public final class OverthrowDiagnostics {
  public static final double MIN_BATTERY_VOLTS = 12.5;
  public static final double TEMP_WARN_C = 50.0;
  public static final double TEMP_FAIL_C = 70.0;
  public static final double VISION_TIMEOUT_SECONDS = 1.0;
  public static final double UPDATE_PERIOD_SECONDS = 0.2; // 5 Hz

  /** Update rate requested for the fault/temperature signals we read. */
  private static final double SIGNAL_HZ = 4.0;

  /** Auto chooser names that count as "no auto selected" (compared lower-case). */
  private static final Set<String> NO_AUTO_NAMES = Set.of("", "none", "do nothing", "nothing");

  /** A sticky fault flag on a device. {@code critical} faults are reported as CRITICAL. */
  public record StickyFault(String description, boolean critical, BooleanSupplier active) {}

  /** A CAN device watched by Overthrow. {@code temperatureC} returns NaN if the device has none. */
  public record Device(
      String name,
      String type,
      int canId,
      BooleanSupplier connected,
      DoubleSupplier temperatureC,
      List<StickyFault> stickyFaults) {
    public String label() {
      return name + " " + type + " (ID " + canId + ")";
    }
  }

  private final List<Device> devices = new ArrayList<>();
  private final List<BaseStatusSignal[]> signalGroups = new ArrayList<>();
  private Device gyro;

  private boolean visionConfigured;
  private BooleanSupplier visionAlive = () -> false;
  private DoubleSupplier visionAgeSeconds = () -> Double.NaN;
  private Supplier<String> autoSelection = () -> "None";

  private final NetworkTable table =
      NetworkTableInstance.getDefault().getTable(OverthrowKeys.PREMATCH_TABLE);
  private final Map<String, NetworkTableEntry> entries = new HashMap<>();
  private double lastRunSeconds = Double.NEGATIVE_INFINITY;
  private boolean allSystemsGo;

  // ------------------------------------------------------------------ registration (call once, at startup)

  /** Watch a Phoenix 6 TalonFX: connection, motor temperature and sticky faults. */
  public OverthrowDiagnostics registerTalonFX(String name, TalonFX motor) {
    StatusSignal<?> temp = motor.getDeviceTemp();
    List<BaseStatusSignal> sigs = new ArrayList<>(List.of(temp));
    List<StickyFault> faults =
        List.of(
            sticky(sigs, "rebooted while enabled (brownout or loose power)", true, motor.getStickyFault_BootDuringEnable()),
            sticky(sigs, "supply undervoltage", false, motor.getStickyFault_Undervoltage()),
            sticky(sigs, "motor over temperature", false, motor.getStickyFault_DeviceTemp()),
            sticky(sigs, "unstable supply voltage", false, motor.getStickyFault_UnstableSupplyV()),
            sticky(sigs, "hardware fault", true, motor.getStickyFault_Hardware()));
    trackSignals(sigs);
    return add(new Device(name, "TalonFX", motor.getDeviceID(), motor::isConnected, temp::getValueAsDouble, faults));
  }

  /** Watch a Phoenix 6 CANcoder: connection and sticky faults (incl. bad magnet). */
  public OverthrowDiagnostics registerCANcoder(String name, CANcoder encoder) {
    List<BaseStatusSignal> sigs = new ArrayList<>();
    List<StickyFault> faults =
        List.of(
            sticky(sigs, "rebooted while enabled (brownout or loose power)", true, encoder.getStickyFault_BootDuringEnable()),
            sticky(sigs, "bad magnet placement", true, encoder.getStickyFault_BadMagnet()),
            sticky(sigs, "supply undervoltage", false, encoder.getStickyFault_Undervoltage()),
            sticky(sigs, "hardware fault", true, encoder.getStickyFault_Hardware()));
    trackSignals(sigs);
    return add(new Device(name, "CANcoder", encoder.getDeviceID(), encoder::isConnected, () -> Double.NaN, faults));
  }

  /** Watch the Phoenix 6 Pigeon2. It also becomes the device behind the gyro check. */
  public OverthrowDiagnostics registerPigeon2(String name, Pigeon2 pigeon) {
    List<BaseStatusSignal> sigs = new ArrayList<>();
    List<StickyFault> faults =
        List.of(
            sticky(sigs, "rebooted while enabled (brownout or loose power)", true, pigeon.getStickyFault_BootDuringEnable()),
            sticky(sigs, "supply undervoltage", false, pigeon.getStickyFault_Undervoltage()),
            sticky(sigs, "hardware fault", true, pigeon.getStickyFault_Hardware()));
    trackSignals(sigs);
    Device d = new Device(name, "Pigeon2", pigeon.getDeviceID(), pigeon::isConnected, () -> Double.NaN, faults);
    gyro = d;
    return add(d);
  }

  /**
   * Watch any other device (e.g. a REV SPARK, if REVLib is in vendordeps) with your own suppliers.
   * Pass {@code () -> Double.NaN} for {@code temperatureC} if the device has no temperature.
   */
  public OverthrowDiagnostics registerDevice(
      String name, String type, int canId, BooleanSupplier connected, DoubleSupplier temperatureC) {
    return add(new Device(name, type, canId, connected, temperatureC, List.of()));
  }

  /**
   * Vision is alive when this NT topic changed within {@link #VISION_TIMEOUT_SECONDS}. Examples:
   * {@code "/photonvision/<camera>/heartbeat"} (PhotonVision) or {@code "/limelight/hb"} (Limelight).
   */
  public OverthrowDiagnostics setVisionHeartbeatTopic(String topic) {
    GenericSubscriber sub = NetworkTableInstance.getDefault().getTopic(topic).genericSubscribe();
    visionAgeSeconds =
        () -> {
          long lastChange = sub.getLastChange();
          return lastChange == 0 ? Double.POSITIVE_INFINITY : (NetworkTablesJNI.now() - lastChange) / 1e6;
        };
    visionAlive = () -> visionAgeSeconds.getAsDouble() < VISION_TIMEOUT_SECONDS;
    visionConfigured = true;
    return this;
  }

  /**
   * Several cameras: vision is alive only when EVERY topic changed within {@link #VISION_TIMEOUT_SECONDS}
   * (the reported age is the stalest camera's).
   */
  public OverthrowDiagnostics setVisionHeartbeatTopics(String... topics) {
    List<GenericSubscriber> subs = new ArrayList<>();
    for (String t : topics) subs.add(NetworkTableInstance.getDefault().getTopic(t).genericSubscribe());
    visionAgeSeconds =
        () -> {
          double worst = 0;
          for (GenericSubscriber sub : subs) {
            long lastChange = sub.getLastChange();
            double age = lastChange == 0 ? Double.POSITIVE_INFINITY : (NetworkTablesJNI.now() - lastChange) / 1e6;
            worst = Math.max(worst, age);
          }
          return worst;
        };
    visionAlive = () -> visionAgeSeconds.getAsDouble() < VISION_TIMEOUT_SECONDS;
    visionConfigured = !subs.isEmpty();
    return this;
  }

  /** Alternative to a heartbeat topic, e.g. {@code () -> visionInputs.connected} from an AdvantageKit IO layer. */
  public OverthrowDiagnostics setVisionConnected(BooleanSupplier connected) {
    visionAlive = connected;
    visionAgeSeconds = () -> Double.NaN;
    visionConfigured = true;
    return this;
  }

  /** Name of the currently selected auto, e.g. {@code () -> autoChooser.getSendableChooser().getSelected()}. */
  public OverthrowDiagnostics setAutoSelection(Supplier<String> selectedAutoName) {
    autoSelection = selectedAutoName;
    return this;
  }

  // ------------------------------------------------------------------ loop

  /** Call from {@code disabledPeriodic()}. Self-throttled to 5 Hz. */
  public void periodic() {
    double now = Timer.getFPGATimestamp();
    if (now - lastRunSeconds < UPDATE_PERIOD_SECONDS) return;
    lastRunSeconds = now;
    refreshSignals();

    // Battery
    double volts = RobotController.getBatteryVoltage();
    boolean batteryOk = volts >= MIN_BATTERY_VOLTS;
    put("Battery/Voltage", volts);
    put("Battery/OK", batteryOk);

    // CAN bus + device connections
    List<String> missing = new ArrayList<>();
    for (Device d : devices) {
      if (!d.connected().getAsBoolean()) missing.add(d.label());
    }
    CANStatus can = RobotController.getCANStatus();
    boolean canOk = missing.isEmpty();
    put("CAN/Expected", devices.size());
    put("CAN/Online", devices.size() - missing.size());
    put("CAN/Missing", missing.toArray(String[]::new));
    put("CAN/Utilization", can.percentBusUtilization * 100.0);
    put("CAN/BusOffCount", can.busOffCount);
    put("CAN/OK", canOk);

    // Gyro
    boolean gyroOk = gyro != null && gyro.connected().getAsBoolean();
    put("Gyro/Registered", gyro != null);
    put("Gyro/Connected", gyroOk);
    put("Gyro/OK", gyroOk);

    // Motor thermals (connected devices that report a temperature)
    List<Device> hot = new ArrayList<>();
    for (Device d : devices) {
      if (d.connected().getAsBoolean() && Double.isFinite(d.temperatureC().getAsDouble())) hot.add(d);
    }
    hot.sort(Comparator.comparingDouble((Device d) -> d.temperatureC().getAsDouble()).reversed());
    double maxTemp = hot.isEmpty() ? 0.0 : hot.get(0).temperatureC().getAsDouble();
    boolean thermalOk = maxTemp < TEMP_FAIL_C;
    List<Device> top = hot.subList(0, Math.min(3, hot.size()));
    put("Thermal/MaxTempC", maxTemp);
    put("Thermal/Hottest", hot.isEmpty() ? "" : hot.get(0).label());
    put("Thermal/TopNames", top.stream().map(Device::name).toArray(String[]::new));
    put("Thermal/TopTempsC", top.stream().mapToDouble(d -> d.temperatureC().getAsDouble()).toArray());
    put("Thermal/MotorCount", hot.size());
    put("Thermal/Warn", maxTemp > TEMP_WARN_C);
    put("Thermal/OK", thermalOk);

    // Vision
    boolean visionOk = visionConfigured && visionAlive.getAsBoolean();
    double age = visionAgeSeconds.getAsDouble();
    put("Vision/Configured", visionConfigured);
    put("Vision/HeartbeatAgeMs", Double.isFinite(age) ? age * 1000.0 : -1.0);
    put("Vision/OK", visionOk);

    // Auto
    String auto = Objects.requireNonNullElse(autoSelection.get(), "");
    boolean autoOk = !NO_AUTO_NAMES.contains(auto.trim().toLowerCase(Locale.ROOT));
    put("Auto/Selected", auto);
    put("Auto/OK", autoOk);

    allSystemsGo = batteryOk && canOk && gyroOk && thermalOk && visionOk && autoOk;
    put("ALL_SYSTEMS_GO", allSystemsGo);
    put("Timestamp", now);
  }

  public boolean isAllSystemsGo() {
    return allSystemsGo;
  }

  public List<Device> getDevices() {
    return Collections.unmodifiableList(devices);
  }

  /** Non-blocking refresh of the cached Phoenix signals (one group per device, so mixed CAN buses are fine). */
  void refreshSignals() {
    for (BaseStatusSignal[] group : signalGroups) BaseStatusSignal.refreshAll(group);
  }

  // ------------------------------------------------------------------ helpers

  private OverthrowDiagnostics add(Device d) {
    devices.add(d);
    return this;
  }

  private static StickyFault sticky(
      List<BaseStatusSignal> sigs, String description, boolean critical, StatusSignal<Boolean> signal) {
    sigs.add(signal);
    return new StickyFault(
        description, critical, () -> signal.getStatus().isOK() && Boolean.TRUE.equals(signal.getValue()));
  }

  /** Make sure our signals keep updating even if the subsystem called optimizeBusUtilization(). */
  private void trackSignals(List<BaseStatusSignal> sigs) {
    BaseStatusSignal[] group = sigs.toArray(new BaseStatusSignal[0]);
    BaseStatusSignal.setUpdateFrequencyForAll(SIGNAL_HZ, group);
    signalGroups.add(group);
  }

  private NetworkTableEntry entry(String key) {
    return entries.computeIfAbsent(key, table::getEntry);
  }

  private void put(String key, boolean v) {
    entry(key).setBoolean(v);
    Logger.recordOutput(OverthrowKeys.LOG_PREFIX + "PreMatch/" + key, v);
  }

  private void put(String key, double v) {
    entry(key).setDouble(v);
    Logger.recordOutput(OverthrowKeys.LOG_PREFIX + "PreMatch/" + key, v);
  }

  private void put(String key, long v) {
    entry(key).setInteger(v);
    Logger.recordOutput(OverthrowKeys.LOG_PREFIX + "PreMatch/" + key, v);
  }

  private void put(String key, String v) {
    entry(key).setString(v);
    Logger.recordOutput(OverthrowKeys.LOG_PREFIX + "PreMatch/" + key, v);
  }

  private void put(String key, String[] v) {
    entry(key).setStringArray(v);
    Logger.recordOutput(OverthrowKeys.LOG_PREFIX + "PreMatch/" + key, v);
  }

  private void put(String key, double[] v) {
    entry(key).setDoubleArray(v);
    Logger.recordOutput(OverthrowKeys.LOG_PREFIX + "PreMatch/" + key, v);
  }
}
