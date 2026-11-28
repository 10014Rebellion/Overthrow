# Overthrow - Team 10014 "Rebellion" pit console

A Swing desktop app with three tabs: [PRE-MATCH] readiness, [TUNING] live overrides and the
[BLACKBOX] fault log. It talks to the robot over NetworkTables 4.

```
src/com/team10014/overthrow/   desktop app (Main, OverthrowFrame, TelemetryModel, NtRobotLink)
robot/                         robot-side classes for frc.robot.overthrow, see robot/README.md
```

## Run

**VS Code (WPILib or regular):** open this folder, wait for the Java extension to finish importing the
Gradle project, then click **Run** above `main` in `Main.java`. Real Robot and Simulation modes work from
there too: the app finds `build/natives`, or unpacks the DLLs from your WPILib 2026 install into
`%LOCALAPPDATA%\Overthrow`.

The Step 1 `javac`/`java` commands no longer work, because the app now needs the ntcore jars on the
classpath. Use Gradle or VS Code instead.

**Terminal:**
```bash
gradlew run
```
```bash
gradlew run --args="--mode=real"
```
`--mode` can be `real`, `sim` or `demo`. If you leave it out, the app opens in the mode you used last
(Offline Demo the first time).

Gradle uses the JDK 17 that WPILib 2026 installs. Your PATH's `java` can be older. The build gets
`ntcore`, `wpiutil` and `wpinet` 2026.2.1 from WPILib's offline Maven repo, falling back to
frcmaven.wpi.edu. It also unpacks the native libraries those jars need into `build/natives`.

Pit laptop copy without Gradle:
```bash
gradlew installDist
```
Then run `build\install\overthrow\bin\overthrow.bat`. That folder contains the jars and natives and can
be copied to another machine.

## Connection modes (header dropdown)

| Mode | Connects to |
|---|---|
| Real Robot | team 10014: 10.100.14.2, roboRIO-10014-FRC.local, USB 172.22.11.2, or the IP the Driver Station reports |
| WPILib Simulation | `127.0.0.1:5810`: run "Simulate Robot Code" in the robot project |
| Offline Demo | no robot; built-in simulator with the test fault scenarios |

If the native libraries can't be loaded (e.g. launched with plain `java`), the app logs a CRITICAL
message and stays in Offline Demo instead of exiting.
