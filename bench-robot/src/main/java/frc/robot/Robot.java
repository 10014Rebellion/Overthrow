// REBELLION 10014

package frc.robot;

import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.configs.Slot0Configs;
import com.ctre.phoenix6.hardware.CANcoder;
import com.ctre.phoenix6.hardware.CANdle;
import com.ctre.phoenix6.hardware.CANrange;
import com.ctre.phoenix6.hardware.Pigeon2;
import com.ctre.phoenix6.hardware.TalonFX;
import edu.wpi.first.wpilibj.smartdashboard.SendableChooser;
import edu.wpi.first.wpilibj.smartdashboard.SmartDashboard;
import frc.robot.overthrow.OverthrowBlackBox;
import frc.robot.overthrow.OverthrowDiagnostics;
import frc.robot.overthrow.OverthrowTunable;
import java.io.File;
import org.littletonrobotics.junction.LoggedRobot;
import org.littletonrobotics.junction.Logger;
import org.littletonrobotics.junction.networktables.NT4Publisher;
import org.littletonrobotics.junction.wpilog.WPILOGWriter;

/**
 * Small test-bench program for the Overthrow pit console (roboRIO 1 friendly).
 *
 * <p>It only READS the bench hardware: no motor is ever commanded to move. Live tuning writes the
 * Talon FX's slot-0 PID gains, so the whole [TUNING] path can be tested on real hardware safely.
 */
public class Robot extends LoggedRobot {
  // ---- Bench hardware (what Phoenix Tuner X shows on the "minitag" CANivore) ----
  private static final CANBus BENCH_BUS = new CANBus("minitag");
  private static final int TALON_ID = 55;
  private static final int CANCODER_ID = 50;
  private static final int PIGEON_ID = 0;
  private static final int CANRANGE_ID = 0;
  private static final int CANDLE_ID = 0;

  /** PhotonVision camera name on the bench, or "" if no camera is connected. */
  private static final String BENCH_CAMERA = "";

  private final TalonFX talon = new TalonFX(TALON_ID, BENCH_BUS);

  // Tunables: keys match the Overthrow app's [TUNING] rows.
  private final OverthrowTunable kP = new OverthrowTunable("Swerve/Drive/kP", 0.35, 0.0, 2.0);
  private final OverthrowTunable kI = new OverthrowTunable("Swerve/Drive/kI", 0.0, 0.0, 0.5);
  private final OverthrowTunable kD = new OverthrowTunable("Swerve/Drive/kD", 0.012, 0.0, 0.2);
  private final OverthrowTunable shooterRpm = new OverthrowTunable("Shooter/TargetRPM", 4200, 0, 6000);
  private final OverthrowTunable intakeSpeed = new OverthrowTunable("Intake/Speed", 0.80, -1, 1);

  private final SendableChooser<String> autoChooser = new SendableChooser<>();
  private final OverthrowDiagnostics diagnostics;
  private final OverthrowBlackBox blackBox;

  public Robot() {
    Logger.recordMetadata("ProjectName", "Overthrow-Bench");
    Logger.addDataReceiver(new NT4Publisher());
    if (isReal() && new File("/U").isDirectory()) {
      Logger.addDataReceiver(new WPILOGWriter()); // only when a USB stick is plugged in
    }
    Logger.start();

    // Auto chooser so the AUTO card can be tested: pick "Bench Test" in the dashboard to pass.
    autoChooser.setDefaultOption("None", "None");
    autoChooser.addOption("Bench Test", "Bench Test");
    SmartDashboard.putData("AutoChooser", autoChooser);

    diagnostics = new OverthrowDiagnostics()
        .registerTalonFX("Bench Talon FX", talon)
        .registerCANcoder("Bench CANcoder", new CANcoder(CANCODER_ID, BENCH_BUS))
        .registerPigeon2("Bench Pigeon2", new Pigeon2(PIGEON_ID, BENCH_BUS))
        .setAutoSelection(autoChooser::getSelected);
    CANrange range = new CANrange(CANRANGE_ID, BENCH_BUS);
    diagnostics.registerDevice("Bench CANrange", "CANrange", CANRANGE_ID, range::isConnected, () -> Double.NaN);
    CANdle candle = new CANdle(CANDLE_ID, BENCH_BUS);
    diagnostics.registerDevice("Bench CANdle", "CANdle", CANDLE_ID, candle::isConnected, () -> Double.NaN);
    if (!BENCH_CAMERA.isEmpty()) {
      diagnostics.setVisionHeartbeatTopic("/photonvision/" + BENCH_CAMERA + "/heartbeat");
    }

    blackBox = new OverthrowBlackBox(diagnostics, null); // no PDH on the bench
  }

  @Override
  public void robotPeriodic() {
    OverthrowTunable.periodic();
    blackBox.periodic();

    // Live tuning -> Talon FX slot 0 (gains only; nothing is ever commanded to move).
    OverthrowTunable.ifChanged(hashCode(), g -> {
      talon.getConfigurator().apply(new Slot0Configs().withKP(g[0]).withKI(g[1]).withKD(g[2]), 0.05);
      blackBox.report(OverthrowBlackBox.Level.INFO,
          String.format("Bench Talon FX slot 0 set to kP=%.3f kI=%.3f kD=%.3f", g[0], g[1], g[2]));
    }, kP, kI, kD);
    Logger.recordOutput("Bench/ShooterTargetRPM", shooterRpm.get());
    Logger.recordOutput("Bench/IntakeSpeed", intakeSpeed.get());
  }

  @Override
  public void disabledPeriodic() {
    diagnostics.periodic();
  }
}
