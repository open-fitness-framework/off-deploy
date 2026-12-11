package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Reads and sets the owner of files, without following symbolic links. */
public interface FileOwners {

  /**
   * An owner.
   *
   * @param uid the user id
   * @param gid the group id
   */
  record Owner(int uid, int gid) {
    @Override
    public String toString() {
      return uid + ":" + gid;
    }
  }

  /**
   * The owner of a file.
   *
   * @param path the file
   * @return its owner
   * @throws IOException if it cannot be read
   */
  Owner owner(Path path) throws IOException;

  /**
   * Sets the owner of a file.
   *
   * @param path the file
   * @param owner the new owner
   * @throws IOException if it cannot be set
   */
  void setOwner(Path path, Owner owner) throws IOException;

  /**
   * The owners on a POSIX file system.
   *
   * @return the implementation
   */
  static FileOwners posix() {
    return new FileOwners() {
      @Override
      public Owner owner(Path path) throws IOException {
        return new Owner(
            (Integer) Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS),
            (Integer) Files.getAttribute(path, "unix:gid", LinkOption.NOFOLLOW_LINKS));
      }

      @Override
      public void setOwner(Path path, Owner owner) throws IOException {
        Files.setAttribute(path, "unix:uid", owner.uid(), LinkOption.NOFOLLOW_LINKS);
        Files.setAttribute(path, "unix:gid", owner.gid(), LinkOption.NOFOLLOW_LINKS);
      }
    };
  }
}
