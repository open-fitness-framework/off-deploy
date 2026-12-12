package org.openfitnessframework.off.deploy.token;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Whether and where the token server serves {@code /metrics}: on a management port of its own,
 * never on the API port.
 *
 * @param enabled whether the management port is opened
 * @param port the management port
 */
public record MetricsSettings(boolean enabled, int port) {

  /** Opens the management port: {@code true} or {@code false} (default). */
  public static final String ENABLED_VARIABLE = "OFF_DEPLOY_METRICS_ENABLED";

  /** The management port, default {@value #DEFAULT_PORT}. */
  public static final String PORT_VARIABLE = "OFF_DEPLOY_METRICS_PORT";

  /** The default management port. */
  public static final int DEFAULT_PORT = 9464;

  /**
   * Reads the settings.
   *
   * @param environment the environment variables
   * @param apiPort the API port, which the management port must differ from
   * @return the settings
   * @throws SettingsException if a value is invalid
   */
  public static MetricsSettings of(Map<String, String> environment, int apiPort)
      throws SettingsException {
    String enabled = text(environment.get(ENABLED_VARIABLE));
    if (enabled != null && !enabled.equals("true") && !enabled.equals("false")) {
      throw new SettingsException(
          "SETTING_INVALID",
          ENABLED_VARIABLE + " is " + enabled + ", but it must be true or false. Fix the setting");
    }
    String port = text(environment.get(PORT_VARIABLE));
    int number = DEFAULT_PORT;
    if (port != null) {
      try {
        number = Integer.parseInt(port);
      } catch (NumberFormatException e) {
        number = -1;
      }
      if (number < 1 || number > 65535) {
        throw new SettingsException(
            "SETTING_INVALID",
            PORT_VARIABLE + " is " + port + ", but it must be a port from 1 to 65535. Fix it");
      }
    }
    boolean on = "true".equals(enabled);
    if (on && number == apiPort) {
      throw new SettingsException(
          "SETTING_INVALID",
          PORT_VARIABLE + " is the API port " + apiPort + ". Choose another management port");
    }
    return new MetricsSettings(on, number);
  }

  /**
   * Metrics off.
   *
   * @return the settings
   */
  public static MetricsSettings off() {
    return new MetricsSettings(false, DEFAULT_PORT);
  }

  private static @Nullable String text(@Nullable String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }
}
