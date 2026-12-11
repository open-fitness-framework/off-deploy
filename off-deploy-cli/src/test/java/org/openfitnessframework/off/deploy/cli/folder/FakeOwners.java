package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;

/**
 * File owners for tests, which do not run as root: owners set here are remembered per file (inode,
 * so they survive a rename); any other file belongs to {@link #DEFAULT}.
 */
public final class FakeOwners implements FileOwners {

  /** The owner of files nobody set an owner for. */
  public static final Owner DEFAULT = new Owner(4242, 4242);

  private final Map<Object, Owner> owners = new HashMap<>();

  /** Whether setting an owner fails, as on a rootless Engine. */
  public boolean failing;

  /** The fake. */
  public FakeOwners() {}

  private static Object key(Path path) throws IOException {
    Object key =
        Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
    if (key == null) {
      throw new IOException("no file key");
    }
    return key;
  }

  @Override
  public Owner owner(Path path) throws IOException {
    return owners.getOrDefault(key(path), DEFAULT);
  }

  @Override
  public void setOwner(Path path, Owner owner) throws IOException {
    if (failing) {
      throw new IOException("operation not permitted");
    }
    owners.put(key(path), owner);
  }
}
