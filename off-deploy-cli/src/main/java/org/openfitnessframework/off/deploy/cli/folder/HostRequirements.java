package org.openfitnessframework.off.deploy.cli.folder;

/**
 * What this release needs from the host. {@code setup} and {@code check} stop below the minimum
 * Engine API version or on another platform than linux/amd64, and warn below the recommended sizes.
 */
public final class HostRequirements {

  /**
   * The lowest Docker Engine API version this release works with: 1.44, Docker Engine 25.0. The
   * image's Docker CLI and Compose plugin talk to the Engine at this version or later.
   */
  public static final String MINIMUM_API_VERSION = "1.44";

  /** The Docker Engine release that brought {@link #MINIMUM_API_VERSION}. */
  public static final String MINIMUM_ENGINE = "25.0";

  /** The recommended memory: 8 GB. */
  public static final long MEMORY_BYTES = 8_000_000_000L;

  /** The recommended number of CPUs. */
  public static final int CPUS = 4;

  /** The recommended free disk where Docker stores its data: 40 GB. */
  public static final long DISK_BYTES = 40_000_000_000L;

  /** The recommended minimum of {@code kernel.yama.ptrace_scope}. */
  public static final int PTRACE_SCOPE = 1;

  private HostRequirements() {}
}
