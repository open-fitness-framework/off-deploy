package org.openfitnessframework.off.deploy.cli.folder;

/**
 * A comment heading in {@code .env} under which settings are grouped.
 *
 * @param title the heading, e.g. {@code Hosts and TLS}
 * @param order where the group goes in a new {@code .env}: lower first
 */
public record SettingsGroup(String title, int order) {

  /** The release reference. */
  public static final SettingsGroup RELEASE = new SettingsGroup("Release", 0);

  /** The stack's identity on the host. */
  public static final SettingsGroup IDENTITY = new SettingsGroup("Identity", 10);

  /** Mode, domain and host names. */
  public static final SettingsGroup HOSTS = new SettingsGroup("Hosts and TLS", 20);

  /** Details of the organisation that operates the stack. */
  public static final SettingsGroup OPERATOR = new SettingsGroup("Operator details", 30);

  /** Sizes and limits of the stack's services. */
  public static final SettingsGroup RESOURCES = new SettingsGroup("Resources", 40);

  /** Backups of the stack. */
  public static final SettingsGroup BACKUP = new SettingsGroup("Backup", 50);

  /** Checks the title. */
  public SettingsGroup {
    if (title.isBlank() || title.contains("\n") || title.contains("\r")) {
      throw new IllegalArgumentException("a group title must be one line of text");
    }
  }
}
