# Overthrow bench robot

A small robot program for the **roboRIO 1 test bench**. The full 2026-C4 code runs out of the
RIO 1's 256 MB after about 2 minutes. This one has nothing but the Overthrow diagnostics, BlackBox and
live tuning for the devices on the `minitag` CANivore. It starts in about 10 s.

It never commands a motor to move. Live tuning only writes the Talon FX's slot-0 PID gains.

## Deploy

Open this folder in WPILib VS Code and run **WPILib: Deploy Robot Code**, or:

```bash
gradlew deploy
```

Then run the Overthrow app in **Real Robot** mode. Data shows about 10 s after the robot code starts.

## Bench hardware (edit the constants at the top of `Robot.java` if it changes)

| Device | CAN ID | Bus |
|---|---|---|
| Talon FX | 55 | minitag |
| CANcoder | 50 | minitag |
| Pigeon 2 | 0 | minitag |
| CANrange | 0 | minitag |
| CANdle | 0 | minitag |

Set `BENCH_CAMERA` to a PhotonVision camera name to enable the vision check. In the dashboard,
pick **Bench Test** in `AutoChooser` to pass the auto check.

## Gotchas

- **Firmware:** devices must run 2026 Phoenix 6 firmware (26.x). Older firmware shows as
  "not responding". Update in Phoenix Tuner X.
- **"No robot code" after a deploy while Phoenix Tuner X is open:** Tuner X can start its
  *Temporary Diagnostics Server* in place of the robot program. Press **Restart Robot Code** in the
  Driver Station (or redeploy). Tuner X keeps working while the robot code runs.
- The `frc/robot/overthrow` classes are copies of `../robot/src/main/java/frc/robot/overthrow`.
  Keep them in sync.
