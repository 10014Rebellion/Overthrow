package com.team10014.overthrow;

import javax.swing.SwingUtilities;

/**
 * Entry point for Overthrow - FRC Team 10014 "Rebellion" pit diagnostics console.
 *
 * <p>Optional argument {@code --mode=real|sim|demo} picks the connection mode; otherwise the mode
 * used last time is restored (Offline Demo on first run).
 */
public final class Main {

    private Main() { }

    public static void main(String[] args) {
        System.setProperty("awt.useSystemAAFontSettings", "on");
        System.setProperty("swing.aatext", "true");

        TelemetryModel.ConnectionMode mode = null;
        for (String a : args) {
            if (a.startsWith("--mode=")) mode = TelemetryModel.parseMode(a.substring("--mode=".length()));
        }
        TelemetryModel.ConnectionMode initial = mode;

        SwingUtilities.invokeLater(() -> {
            OverthrowFrame.installTheme();
            TelemetryModel model = new TelemetryModel();
            OverthrowFrame frame = new OverthrowFrame(model);
            frame.setVisible(true);
            model.start(initial);
        });
    }
}
