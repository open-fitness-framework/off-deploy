package org.openfitnessframework.off.deploy.cli.folder;

import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.List;
import java.util.OptionalInt;

/** Tools for tests: the real registry with fakes for Docker, owners and the kernel. */
public final class TestTools {

  private TestTools() {}

  /**
   * Tools with the registry found on the class path.
   *
   * @param docker the Docker fake
   * @param owners the owners fake
   * @return the tools
   */
  public static FolderTools of(FakeDocker docker, FakeOwners owners) {
    return of(Registry.load(), docker, owners, () -> OptionalInt.of(1));
  }

  /**
   * Tools with a given registry and kernel.
   *
   * @param registry the registry
   * @param docker the Docker fake
   * @param owners the owners fake
   * @param kernel the kernel
   * @return the tools
   */
  public static FolderTools of(
      Registry registry, FakeDocker docker, FakeOwners owners, Kernel kernel) {
    return of(registry, docker, owners, kernel, "");
  }

  /**
   * Tools of a release.
   *
   * @param registry the registry
   * @param docker the Docker fake
   * @param owners the owners fake
   * @param kernel the kernel
   * @param version the version of the installed release
   * @return the tools
   */
  public static FolderTools of(
      Registry registry, FakeDocker docker, FakeOwners owners, Kernel kernel, String version) {
    return new FolderTools(registry, docker, owners, kernel, new Guide(version));
  }

  /**
   * The core registration plus others.
   *
   * @param more more registrations
   * @return the registry
   */
  public static Registry registry(FolderRegistration... more) {
    List<FolderRegistration> all = new java.util.ArrayList<>();
    all.add(new CoreRegistration());
    all.addAll(List.of(more));
    return Registry.of(all);
  }

  /**
   * A seeded source of randomness.
   *
   * @param seed the seed
   * @return the source
   */
  public static SecureRandom random(String seed) {
    try {
      SecureRandom random = SecureRandom.getInstance("SHA1PRNG");
      random.setSeed(seed.getBytes(StandardCharsets.UTF_8));
      return random;
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
