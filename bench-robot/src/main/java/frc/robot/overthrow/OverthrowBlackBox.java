// REBELLION 10014

package frc.robot.overthrow;

import edu.wpi.first.hal.can.CANStatus;
import edu.wpi.first.networktables.IntegerPublisher;
import edu.wpi.first.networktables.NetworkTable;
import edu.wpi.first.networktables.NetworkTableInstance;
import edu.wpi.first.networktables.PubSubOption;
import edu.wpi.first.networktables.StringPublisher;
import edu.wpi.first.wpilibj.DriverStation;
import edu.wpi.first.wpilibj.PowerDistribution;
import edu.wpi.first.wpilibj.RobotController;
import edu.wpi.first.wpilibj.Timer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.littletonrobotics.junction.Logger;

/**
 * Plain-English fault recorder for the Overthrow [BLACKBOX] tab.
 *
 * <p>Call {@link #periodic()} from {@code robotPeriodic()} so it also catches faults while enabled.
 * Brownout and voltage sag are checked every loop (cheap HAL reads); PDH current, CAN bus-off,
 * device disconnects and sticky faults are polled at 4 Hz.
 *
 * <p>Each event becomes one line such as {@code [01:12.4] CRITICAL: Brownout triggered - ...}, published
 * to {@code /Overthrow/BlackBox/LatestFault} (with sendAll, so the app receives every line even if
 * several happen within one NT flush) and recorded via {@code Logger.recordOutput}.
 */
public final class OverthrowBlackBox {
  public enum Level {
    INFO,
    WARN,
    CRITICAL
  }

  public static final double SAG_WARN_VOLTS = 9.0;
  public static final double CURRENT_SPIKE_AMPS = 250.0;
  private static final double POLL_PERIOD_SECONDS = 0.25;
  private static final int MAX_EVENTS_PER_SECOND = 10;

  private final OverthrowDiagnostics diagnostics; // nullable
  private final PowerDistribution powerDistribution; // nullable
  private final StringPublisher latestFault;
  private final IntegerPublisher eventCount;

  private final Set<String> activeStickies = new HashSet<>();
  private final Set<String> disconnected = new HashSet<>();
  private boolean wasBrownedOut;
  private boolean sagLatched;
  private boolean spikeLatched;
  private boolean pdBrownoutLatched;
  private boolean wasFms;
  private long lastBusOffCount = -1;
  private double lastPollSeconds = Double.NEGATIVE_INFINITY;
  private double rateWindowStart;
  private int rateWindowCount;
  private long events;

  /**
   * @param diagnostics device registry to watch for sticky faults / disconnects (may be null)
   * @param powerDistribution your existing PDH/PDP instance for current-spike checks (may be null).
   *     Pass the one you already own rather than creating a second instance.
   */
  public OverthrowBlackBox(OverthrowDiagnostics diagnostics, PowerDistribution powerDistribution) {
    this.diagnostics = diagnostics;
    this.powerDistribution = powerDistribution;
    NetworkTable table = NetworkTableInstance.getDefault().getTable(OverthrowKeys.BLACKBOX_TABLE);
    latestFault =
        table.getStringTopic("LatestFault").publish(PubSubOption.sendAll(true), PubSubOption.keepDuplicates(true));
    eventCount = table.getIntegerTopic("EventCount").publish();
    report(Level.INFO, "Overthrow BlackBox online");
  }

  /** Call from {@code robotPeriodic()}. */
  public void periodic() {
    double now = Timer.getFPGATimestamp();
    double volts = RobotController.getBatteryVoltage();

    boolean browned = RobotController.isBrownedOut();
    if (browned && !wasBrownedOut) {
      report(Level.CRITICAL, f("Brownout triggered - battery dipped to %.1fV, roboRIO disabled motor outputs", volts));
    } else if (!browned && wasBrownedOut) {
      report(Level.INFO, f("Recovered from brownout - battery back to %.1fV", volts));
    }
    wasBrownedOut = browned;

    if (!browned && !sagLatched && volts < SAG_WARN_VOLTS) {
      sagLatched = true;
      report(Level.WARN, f("Voltage sag to %.1fV - close to brownout threshold (%.1fV)", volts, RobotController.getBrownoutVoltage()));
    } else if (sagLatched && volts > SAG_WARN_VOLTS + 1.0) {
      sagLatched = false;
    }

    if (now - lastPollSeconds < POLL_PERIOD_SECONDS) return;
    lastPollSeconds = now;
    pollPowerDistribution(volts);
    pollCanBus();
    pollDevices();
    pollFms();
  }

  /** Record your own event, e.g. {@code blackBox.report(Level.WARN, "Intake jam detected")}. */
  public void report(Level level, String message) {
    double now = Timer.getFPGATimestamp();
    if (now - rateWindowStart >= 1.0) {
      rateWindowStart = now;
      rateWindowCount = 0;
    }
    if (++rateWindowCount > MAX_EVENTS_PER_SECOND && level != Level.CRITICAL) return;

    String line = "[" + stamp(now) + "] " + level + ": " + message;
    latestFault.set(line);
    eventCount.set(++events);
    Logger.recordOutput(OverthrowKeys.LOG_PREFIX + "BlackBox/LatestFault", line);
    Logger.recordOutput(OverthrowKeys.LOG_PREFIX + "BlackBox/EventCount", events);
    if (level == Level.CRITICAL) DriverStation.reportWarning("[Overthrow] " + line, false);
  }

  // ------------------------------------------------------------------ polls (4 Hz)

  private void pollPowerDistribution(double volts) {
    if (powerDistribution == null) return;
    double total = powerDistribution.getTotalCurrent();
    if (!spikeLatched && total > CURRENT_SPIKE_AMPS) {
      spikeLatched = true;
      double[] currents = powerDistribution.getAllCurrents();
      int worst = 0;
      for (int i = 1; i < currents.length; i++) if (currents[i] > currents[worst]) worst = i;
      report(Level.WARN, f("Current spike - %.0fA total draw at %.1fV (highest: channel %d at %.0fA)",
          total, volts, worst, currents.length > 0 ? currents[worst] : 0.0));
    } else if (spikeLatched && total < CURRENT_SPIKE_AMPS * 0.8) {
      spikeLatched = false;
    }

    boolean pdBrownout = powerDistribution.getStickyFaults().Brownout;
    if (pdBrownout && !pdBrownoutLatched) {
      report(Level.CRITICAL, "PDH sticky BROWNOUT fault is set - a brownout happened since faults were last cleared");
    }
    pdBrownoutLatched = pdBrownout;
  }

  private void pollCanBus() {
    CANStatus can = RobotController.getCANStatus();
    if (lastBusOffCount >= 0 && can.busOffCount > lastBusOffCount) {
      report(Level.CRITICAL, f("CAN bus-off event (count %d) - check CAN wiring and termination", can.busOffCount));
    }
    lastBusOffCount = can.busOffCount;
  }

  private void pollDevices() {
    if (diagnostics == null) return;
    diagnostics.refreshSignals();
    for (OverthrowDiagnostics.Device d : diagnostics.getDevices()) {
      boolean connected = d.connected().getAsBoolean();
      if (!connected && disconnected.add(d.label())) {
        report(Level.CRITICAL, d.label() + " stopped responding on CAN");
      } else if (connected && disconnected.remove(d.label())) {
        report(Level.INFO, d.label() + " back online on CAN");
      }
      if (!connected) continue;

      for (OverthrowDiagnostics.StickyFault s : d.stickyFaults()) {
        String key = d.label() + "|" + s.description();
        boolean active = s.active().getAsBoolean();
        if (active && activeStickies.add(key)) {
          report(s.critical() ? Level.CRITICAL : Level.WARN, d.label() + " sticky fault: " + s.description());
        } else if (!active) {
          activeStickies.remove(key);
        }
      }
    }
  }

  private void pollFms() {
    boolean fms = DriverStation.isFMSAttached();
    if (fms != wasFms) {
      report(Level.INFO, fms ? "FMS attached - Overthrow tuning locked" : "FMS detached");
      wasFms = fms;
    }
  }

  // ------------------------------------------------------------------ helpers

  private static String stamp(double fpgaSeconds) {
    int totalTenths = (int) Math.round(fpgaSeconds * 10);
    int minutes = totalTenths / 600;
    double seconds = (totalTenths % 600) / 10.0;
    return String.format(Locale.US, "%02d:%04.1f", minutes, seconds);
  }

  private static String f(String fmt, Object... args) {
    return String.format(Locale.US, fmt, args);
  }
}
