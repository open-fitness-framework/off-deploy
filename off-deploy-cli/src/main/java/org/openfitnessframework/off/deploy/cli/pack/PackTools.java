package org.openfitnessframework.off.deploy.cli.pack;

import dev.sigstore.TrustedRootProvider;
import java.net.URI;
import java.nio.file.Path;
import java.util.function.Function;

/**
 * Where packs come from and whom their attestations trust. Only tests pass others than {@link
 * #system()}; no option or setting changes them.
 *
 * @param api GitHub's API, ending in {@code /}
 * @param web GitHub's release files, ending in {@code /}
 * @param trust Sigstore's trust root, given a folder for its cache
 */
public record PackTools(URI api, URI web, Function<Path, TrustedRootProvider> trust) {

  /**
   * GitHub and Sigstore's public trust root.
   *
   * @return the tools
   */
  public static PackTools system() {
    return new PackTools(
        URI.create("https://api.github.com/"),
        URI.create("https://github.com/"),
        AttestationVerifier::publicTrust);
  }
}
