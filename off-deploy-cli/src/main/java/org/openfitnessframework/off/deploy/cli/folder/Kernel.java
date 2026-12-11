package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.OptionalInt;

/** Kernel settings the host checks read. */
@FunctionalInterface
public interface Kernel {

  /**
   * The value of {@code kernel.yama.ptrace_scope}.
   *
   * @return the value, or empty if the kernel has no Yama
   */
  OptionalInt ptraceScope();

  /**
   * Reads {@code /proc/sys}, which shows the host's kernel settings in a container too.
   *
   * @param procSys the {@code /proc/sys} folder
   * @return the implementation
   */
  static Kernel proc(Path procSys) {
    return () -> {
      try {
        String value =
            Files.readString(
                procSys.resolve("kernel/yama/ptrace_scope"), StandardCharsets.US_ASCII);
        return OptionalInt.of(Integer.parseInt(value.strip()));
      } catch (IOException | NumberFormatException e) {
        return OptionalInt.empty();
      }
    };
  }
}
