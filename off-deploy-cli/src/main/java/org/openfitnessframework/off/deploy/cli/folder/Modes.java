package org.openfitnessframework.off.deploy.cli.folder;

import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

/** File modes as octal text. */
final class Modes {

  private Modes() {}

  static String octal(Set<PosixFilePermission> permissions) {
    int value = 0;
    for (PosixFilePermission permission : permissions) {
      value |= bit(permission);
    }
    return String.format("0%03o", value);
  }

  private static int bit(PosixFilePermission permission) {
    return switch (permission) {
      case OWNER_READ -> 0400;
      case OWNER_WRITE -> 0200;
      case OWNER_EXECUTE -> 0100;
      case GROUP_READ -> 040;
      case GROUP_WRITE -> 020;
      case GROUP_EXECUTE -> 010;
      case OTHERS_READ -> 04;
      case OTHERS_WRITE -> 02;
      case OTHERS_EXECUTE -> 01;
    };
  }
}
