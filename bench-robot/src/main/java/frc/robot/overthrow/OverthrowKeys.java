// REBELLION 10014

package frc.robot.overthrow;

/**
 * NetworkTables topic names shared by the robot and the Overthrow desktop app.
 *
 * <p>Keep in sync with {@code com.team10014.overthrow.NtRobotLink} in the desktop app.
 */
public final class OverthrowKeys {
  private OverthrowKeys() {}

  public static final String ROOT = "/Overthrow";

  /** Pre-match readiness checks (written by {@link OverthrowDiagnostics}). */
  public static final String PREMATCH_TABLE = ROOT + "/PreMatch";

  public static final String ALL_SYSTEMS_GO = PREMATCH_TABLE + "/ALL_SYSTEMS_GO";

  /** Plain-English event feed (written by {@link OverthrowBlackBox}). */
  public static final String BLACKBOX_TABLE = ROOT + "/BlackBox";

  public static final String BLACKBOX_LATEST_FAULT = BLACKBOX_TABLE + "/LatestFault";

  /** Live-tunable values live under here, e.g. {@code /Tuning/Swerve/Drive/kP}. */
  public static final String TUNING_ROOT = "/Tuning";

  /** Tuning gate state (robot -> app). */
  public static final String TUNING_TABLE = ROOT + "/Tuning";

  public static final String TUNING_LOCKED = TUNING_TABLE + "/Locked";
  public static final String TUNING_LOCK_REASON = TUNING_TABLE + "/LockReason";

  /** Default value of each tunable, e.g. {@code /Overthrow/Tuning/Default/Swerve/Drive/kP}. */
  public static final String TUNING_DEFAULTS = TUNING_TABLE + "/Default";

  /** Tuning arm switch + heartbeat (app -> robot). */
  public static final String TUNING_ARMED = TUNING_TABLE + "/Armed";

  public static final String TUNING_HEARTBEAT = TUNING_TABLE + "/Heartbeat";

  /** AdvantageKit output key prefix (appears at /AdvantageKit/RealOutputs/Overthrow/...). */
  public static final String LOG_PREFIX = "Overthrow/";
}
