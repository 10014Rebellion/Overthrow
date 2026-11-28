# Overthrow robot-side diagnostics (`frc.robot.overthrow`)

Drop-in classes for the Team 10014 robot repo. They were compile-checked against WPILib 2026.2.1,
Phoenix 6 26.3.1 and AdvantageKit 26.0.2. No new vendordeps are needed: only Phoenix 6, AdvantageKit
and WPILib are used.

| File | What it does | Call from |
|---|---|---|
| `OverthrowKeys.java` | NetworkTables topic names shared with the desktop app | - |
| `OverthrowDiagnostics.java` | Battery / CAN / gyro / thermal / vision / auto checks, master `/Overthrow/PreMatch/ALL_SYSTEMS_GO` | `disabledPeriodic()` (self-throttled to 5 Hz) |
| `OverthrowBlackBox.java` | Brownout, voltage sag, PDH current spikes, CAN bus-off, device dropouts, sticky faults to `/Overthrow/BlackBox/LatestFault` + `Logger.recordOutput` | `robotPeriodic()` |
| `OverthrowTunable.java` | `LoggedTunableNumber`-style values under `/Tuning/...`, hard-locked while `DriverStation.isFMSAttached()` | `OverthrowTunable.periodic()` in `robotPeriodic()` |

## 1. Put it on the branch

```bash
git checkout -b feature/overthrow-diagnostics
```
Copy `robot/src/main/java/frc/robot/overthrow/` into the robot repo at
`src/main/java/frc/robot/overthrow/`, then `./gradlew build`.

## 2. Wire it into `Robot.java`

```java
import frc.robot.overthrow.OverthrowBlackBox;
import frc.robot.overthrow.OverthrowDiagnostics;
import frc.robot.overthrow.OverthrowTunable;

private OverthrowDiagnostics mOverthrowDiagnostics;
private OverthrowBlackBox mOverthrowBlackBox;

public Robot() {
    beginAKLogger();
    startWebServers();
    mTracker = new TransitionTracker();
    mRobotContainer = new RobotContainer();

    if (RobotConstants.kCurrentMode != RobotConstants.Mode.REPLAY) { // pit tooling, skip in log replay
        mOverthrowDiagnostics = mRobotContainer.buildOverthrowDiagnostics();
        mOverthrowBlackBox = new OverthrowBlackBox(mOverthrowDiagnostics, null /* or your PowerDistribution */);
    }
    FollowPathCommand.warmupCommand().schedule();
}

@Override
public void robotPeriodic() {
    PhoenixUtil.refreshAll();
    OverthrowTunable.periodic();            // before the scheduler, so subsystems see this loop's gate state
    CommandScheduler.getInstance().run();
    if (mOverthrowBlackBox != null) mOverthrowBlackBox.periodic();
    // ... existing GameStates logging ...
}

@Override
public void disabledPeriodic() {
    mRobotContainer.getDrivetrain().runSwerve(Optional.of(new ChassisSpeeds()));
    if (mOverthrowDiagnostics != null) mOverthrowDiagnostics.periodic();
}
```

## 3. Register your hardware (`RobotContainer`)

The getters below are placeholders. Swap in however your drivetrain and subsystems expose their
Phoenix 6 devices.

```java
public OverthrowDiagnostics buildOverthrowDiagnostics() {
    OverthrowDiagnostics d = new OverthrowDiagnostics();
    for (var m : mDrivetrain.getModules()) {
        d.registerTalonFX(m.getName() + " Drive", m.getDriveMotor());
        d.registerTalonFX(m.getName() + " Steer", m.getSteerMotor());
        d.registerCANcoder(m.getName() + " Encoder", m.getCANcoder());
    }
    d.registerPigeon2("Pigeon2", mDrivetrain.getPigeon2());
    d.registerTalonFX("Shooter Left", mShooter.getLeftMotor());
    // REV or other devices: d.registerDevice("Intake", "SPARK MAX", 41, () -> ok, () -> tempC);

    d.setVisionHeartbeatTopic("/photonvision/front/heartbeat");   // or "/limelight/hb"
    // ...or from an AdvantageKit vision IO: d.setVisionConnected(() -> mVisionInputs.connected);

    d.setAutoSelection(() -> mAutoChooser.getSendableChooser().getSelected()); // must return the auto's name
    return d;
}
```

Notes:
- Registering calls `setUpdateFrequency(4 Hz)` on each device's temperature and sticky-fault signals,
  so they keep updating even if a subsystem calls `optimizeBusUtilization()`. Signals are refreshed
  with the non-blocking `BaseStatusSignal.refreshAll`, one device at a time, so mixing rio and CANivore
  devices is fine.
- "No auto" means a selection of `""`, `None`, `Do Nothing` or `Nothing`.
- Pass the `PowerDistribution` you already own to `OverthrowBlackBox`. Don't construct a second one.

## 4. Live tuning (`OverthrowTunable`)

Keys must match the desktop app's `[TUNING]` rows (`TelemetryModel.TUNING_PARAMS`):

```java
private final OverthrowTunable kP = new OverthrowTunable("Swerve/Drive/kP", 0.35, 0.0, 2.0);
private final OverthrowTunable kI = new OverthrowTunable("Swerve/Drive/kI", 0.0, 0.0, 0.5);
private final OverthrowTunable kD = new OverthrowTunable("Swerve/Drive/kD", 0.012, 0.0, 0.2);
private final OverthrowTunable shooterRpm = new OverthrowTunable("Shooter/TargetRPM", 4200, 0, 6000);
private final OverthrowTunable intakeSpeed = new OverthrowTunable("Intake/Speed", 0.80, -1, 1);

@Override
public void periodic() {
    OverthrowTunable.ifChanged(hashCode(), g -> {
        Slot0Configs slot0 = new Slot0Configs().withKP(g[0]).withKI(g[1]).withKD(g[2]);
        for (TalonFX m : mDriveMotors) m.getConfigurator().apply(slot0, 0.0); // 0 s timeout = don't block the loop
    }, kP, kI, kD);
    double rpm = shooterRpm.get();
}
```

How the safety gate works:
- Values live at `/Tuning/<key>` as AdvantageKit `LoggedNetworkNumber`s, so every change is a logged
  input and replays correctly.
- A new value is only accepted while all of these are true:
  - `TUNING_ENABLED` is true;
  - `DriverStation.isFMSAttached()` is false;
  - the app's master switch is on (`/Overthrow/Tuning/Armed`);
  - the app's heartbeat is less than 2 s old. If the laptop disconnects, the gate re-locks within 2 s.
- While the gate is locked, `get()` returns the last accepted value. On the field this means FMS freezes
  every gain, whatever is on NetworkTables.
- The robot publishes `/Overthrow/Tuning/{Locked,LockReason}`, `/Overthrow/Tuning/Default/<key>` and
  `Overthrow/Tuning/Applied/<key>` (AdvantageKit output). The app uses these to show what the robot is
  actually running.
- For competition builds you can set `OverthrowTunable.TUNING_ENABLED = false`. Every tunable then
  returns its default.

## Topics published

```
/Overthrow/PreMatch/ALL_SYSTEMS_GO, Timestamp
/Overthrow/PreMatch/Battery/{OK,Voltage}
/Overthrow/PreMatch/CAN/{OK,Online,Expected,Missing,Utilization,BusOffCount}
/Overthrow/PreMatch/Gyro/{OK,Registered,Connected}
/Overthrow/PreMatch/Thermal/{OK,Warn,MaxTempC,Hottest,TopNames,TopTempsC,MotorCount}
/Overthrow/PreMatch/Vision/{OK,Configured,HeartbeatAgeMs}
/Overthrow/PreMatch/Auto/{OK,Selected}
/Overthrow/BlackBox/{LatestFault,EventCount}
/Overthrow/Tuning/{Locked,LockReason,Default/<key>}         robot -> app
/Overthrow/Tuning/{Armed,Heartbeat}, /Tuning/<key>          app -> robot
```
Everything is also recorded with AdvantageKit under `Overthrow/...`, so it shows up in AdvantageScope.
