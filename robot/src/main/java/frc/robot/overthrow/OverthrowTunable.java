// REBELLION 10014

package frc.robot.overthrow;

import edu.wpi.first.networktables.NetworkTableEntry;
import edu.wpi.first.networktables.NetworkTableInstance;
import edu.wpi.first.wpilibj.DriverStation;
import edu.wpi.first.wpilibj.Timer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.littletonrobotics.junction.Logger;
import org.littletonrobotics.junction.networktables.LoggedNetworkBoolean;
import org.littletonrobotics.junction.networktables.LoggedNetworkNumber;

/**
 * A live-tunable number for the Overthrow [TUNING] tab. It follows AdvantageKit's
 * {@code LoggedTunableNumber} pattern, plus a safety gate.
 *
 * <p>Each value lives at {@code /Tuning/<key>} as a {@link LoggedNetworkNumber}, so every change the
 * app makes is an AdvantageKit input and replays deterministically.
 *
 * <p><b>Safety gate</b>: a new value is accepted only while ALL of these hold:
 * <ul>
 *   <li>{@link #TUNING_ENABLED} is true (compile-time kill switch for competition builds),
 *   <li>{@code DriverStation.isFMSAttached()} is false (hard lock on the field),
 *   <li>the Overthrow app has armed tuning ({@code /Overthrow/Tuning/Armed}), and
 *   <li>the app's heartbeat is fresh (so a laptop that disconnects while armed re-locks within 2 s).
 * </ul>
 * While locked, {@link #get()} keeps returning the last accepted value, whatever is on NetworkTables.
 *
 * <p>Call {@link #periodic()} once per loop from {@code robotPeriodic()}.
 *
 * <pre>{@code
 * private final OverthrowTunable kP = new OverthrowTunable("Swerve/Drive/kP", 0.35, 0.0, 2.0);
 * ...
 * OverthrowTunable.ifChanged(hashCode(), g -> applyDriveGains(g[0], g[1], g[2]), kP, kI, kD);
 * }</pre>
 */
public final class OverthrowTunable {
  /** Set to false to compile tuning out entirely: every tunable then returns its default. */
  public static final boolean TUNING_ENABLED = true;

  public static final double HEARTBEAT_TIMEOUT_SECONDS = 2.0;

  private static final List<OverthrowTunable> ALL = new ArrayList<>();
  private static final LoggedNetworkBoolean ARMED =
      TUNING_ENABLED ? new LoggedNetworkBoolean(OverthrowKeys.TUNING_ARMED, false) : null;
  private static final LoggedNetworkNumber HEARTBEAT =
      TUNING_ENABLED ? new LoggedNetworkNumber(OverthrowKeys.TUNING_HEARTBEAT, 0.0) : null;
  private static final NetworkTableEntry LOCKED_ENTRY =
      NetworkTableInstance.getDefault().getEntry(OverthrowKeys.TUNING_LOCKED);
  private static final NetworkTableEntry REASON_ENTRY =
      NetworkTableInstance.getDefault().getEntry(OverthrowKeys.TUNING_LOCK_REASON);

  private static boolean gateOpen;
  private static String lockReason = "Not evaluated yet";
  private static double lastHeartbeatValue;
  private static double lastHeartbeatSeconds = Double.NEGATIVE_INFINITY;

  private final String key;
  private final double defaultValue;
  private final double min;
  private final double max;
  private final LoggedNetworkNumber networkNumber; // null when TUNING_ENABLED is false
  private double accepted;
  private final Map<Integer, Double> lastSeenById = new HashMap<>();

  public OverthrowTunable(String key, double defaultValue) {
    this(key, defaultValue, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);
  }

  /** Values pushed outside {@code [min, max]} are clamped. */
  public OverthrowTunable(String key, double defaultValue, double min, double max) {
    this.key = key;
    this.defaultValue = defaultValue;
    this.min = min;
    this.max = max;
    this.accepted = defaultValue;
    this.networkNumber =
        TUNING_ENABLED ? new LoggedNetworkNumber(OverthrowKeys.TUNING_ROOT + "/" + key, defaultValue) : null;
    NetworkTableInstance.getDefault().getEntry(OverthrowKeys.TUNING_DEFAULTS + "/" + key).setDouble(defaultValue);
    ALL.add(this);
  }

  /** Current value: the latest NT value if the gate is open, otherwise the last accepted value. */
  public double get() {
    if (networkNumber == null) return defaultValue;
    double requested = networkNumber.get();
    if (gateOpen && Double.isFinite(requested)) accepted = Math.max(min, Math.min(max, requested));
    return accepted;
  }

  public String getKey() {
    return key;
  }

  /** True once per change for each caller {@code id} (use {@code hashCode()} of the caller). */
  public boolean hasChanged(int id) {
    double value = get();
    Double last = lastSeenById.put(id, value);
    return last == null || last != value;
  }

  /** Runs {@code action} with all current values if any of them changed since this {@code id} last looked. */
  public static void ifChanged(int id, Consumer<double[]> action, OverthrowTunable... tunables) {
    boolean changed = false;
    for (OverthrowTunable t : tunables) changed |= t.hasChanged(id); // no short-circuit: update every tracker
    if (changed) action.accept(Arrays.stream(tunables).mapToDouble(OverthrowTunable::get).toArray());
  }

  public static void ifChanged(int id, Runnable action, OverthrowTunable... tunables) {
    ifChanged(id, values -> action.run(), tunables);
  }

  public static boolean isGateOpen() {
    return gateOpen;
  }

  /** Call once per loop from {@code robotPeriodic()}: updates the safety gate and logs applied values. */
  public static void periodic() {
    String reason;
    if (!TUNING_ENABLED) {
      reason = "Tuning disabled in robot code";
    } else {
      double now = Timer.getFPGATimestamp();
      double hb = HEARTBEAT.get();
      if (hb != lastHeartbeatValue) {
        lastHeartbeatValue = hb;
        lastHeartbeatSeconds = now;
      }
      boolean appAlive = now - lastHeartbeatSeconds < HEARTBEAT_TIMEOUT_SECONDS;
      if (DriverStation.isFMSAttached()) reason = "FMS attached";
      else if (!ARMED.get()) reason = "Not armed in Overthrow";
      else if (!appAlive) reason = "Overthrow heartbeat lost";
      else reason = "";
    }

    boolean open = reason.isEmpty();
    if (open != gateOpen || !reason.equals(lockReason)) {
      System.out.println("[Overthrow] Tuning " + (open ? "UNLOCKED" : "LOCKED: " + reason));
    }
    gateOpen = open;
    lockReason = reason;
    LOCKED_ENTRY.setBoolean(!open);
    REASON_ENTRY.setString(reason);
    Logger.recordOutput(OverthrowKeys.LOG_PREFIX + "Tuning/Locked", !open);
    Logger.recordOutput(OverthrowKeys.LOG_PREFIX + "Tuning/LockReason", reason);

    // Published at /AdvantageKit/RealOutputs/Overthrow/Tuning/Applied/<key>; the app shows these as "ON ROBOT".
    for (OverthrowTunable t : ALL) {
      Logger.recordOutput(OverthrowKeys.LOG_PREFIX + "Tuning/Applied/" + t.key, t.get());
    }
  }
}
