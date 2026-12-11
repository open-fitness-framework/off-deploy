package org.openfitnessframework.off.deploy.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.token.SigningKeys;
import org.openfitnessframework.off.deploy.token.TokenFileException;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code off-deploy token rotate}: adds a next signing key, or replaces all keys at once. */
@Command(
    name = "rotate",
    mixinStandardHelpOptions = true,
    description = {
      "Adds a next signing key to secrets/token-keys: it is published at once and signs 10 minutes"
          + " later, while the current key goes on signing until then. Previous keys that stopped"
          + " signing more than 24 hours and 60 seconds ago are removed. Without a key file it"
          + " creates a first key that signs at once. Needs --yes.",
      "With --emergency (for a leaked key) one new key signs at once and every other key is"
          + " removed: every outstanding token stops working."
    })
final class RotateCommand extends FolderCommand implements Callable<Integer> {

  @Option(names = "--yes", description = "Confirms the rotation.")
  boolean yes;

  @Option(
      names = "--emergency",
      description = "Replace every key with one new key at once (for a leaked key).")
  boolean emergency;

  private boolean deploymentFolder;

  RotateCommand(CliContext context) {
    super(context);
  }

  @Override
  @SuppressWarnings("try") // the lock is held by the try block
  public Integer call() {
    Path folder = folder();
    FolderAccess access = access();
    FolderAccess.Opened opened = access.open(folder, false, findings);
    if (opened == null) {
      return report();
    }
    deploymentFolder = opened.hasEnv();
    Path file = files(folder).keysFile();
    if (!yes) {
      error(
          "CONFIRMATION_REQUIRED",
          emergency
              ? "token rotate --emergency would replace every signing key in "
                  + file
                  + " with one new key at once, so every outstanding token will stop working"
                  + " and every client must fetch a new one. Run it again with --emergency --yes"
              : "token rotate would add a next signing key to "
                  + file
                  + " that signs "
                  + SigningKeys.NEXT_KEY_DELAY.toMinutes()
                  + " minutes later, and remove previous keys that stopped signing more than 24"
                  + " hours and 60 seconds ago. Run it again with --yes");
      return report();
    }
    Path keysFolder = Objects.requireNonNull(file.toAbsolutePath().getParent());
    try (java.io.Closeable lock = FolderAccess.lock(keysFolder)) {
      rotate(access, file, context.clock().instant());
    } catch (IOException e) {
      error(
          "FOLDER_NOT_WRITABLE",
          keysFolder + " cannot be locked for writing. Make it writable and run the command again");
    }
    return report();
  }

  /**
   * In a deployment folder the key file belongs to the services' user; elsewhere it keeps its
   * owner.
   */
  private boolean write(FolderAccess access, Path file, byte[] content) {
    return deploymentFolder
        ? access.writeSecret(file, content, findings)
        : access.writeLooseSecret(file, content, findings);
  }

  private void rotate(FolderAccess access, Path file, Instant now) {
    if (emergency || !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      SigningKeys keys =
          emergency
              ? SigningKeys.emergency(now, context.random())
              : SigningKeys.first(now, context.random());
      if (write(access, file, keys.content())) {
        SigningKeys.Key key = keys.signingKey(now);
        context
            .out()
            .println(
                "Signing key "
                    + key.kid()
                    + " signs from now on ("
                    + key.signsFrom()
                    + ")"
                    + (emergency
                        ? "; every other key was removed. Tokens signed before stop working as"
                            + " soon as the services fetch the new JWKS."
                        : "; it is the first key in " + file + "."));
      }
      return;
    }
    SigningKeys keys;
    try {
      keys = SigningKeys.read(file);
    } catch (TokenFileException e) {
      error(
          "KEY_FILE_INVALID",
          e.getMessage() + ". Fix or move the file, then run token rotate again");
      return;
    }
    SigningKeys.Rotation rotation = keys.rotate(now, context.random());
    if (rotation.changed() && !write(access, file, rotation.keys().content())) {
      return;
    }
    for (String kid : rotation.removed()) {
      context
          .out()
          .println(
              "Removed previous key "
                  + kid
                  + ": it stopped signing more than 24 hours and 60 seconds ago.");
    }
    for (Map.Entry<String, Instant> kept : rotation.kept().entrySet()) {
      context
          .out()
          .println(
              "Kept previous key "
                  + kept.getKey()
                  + " until "
                  + kept.getValue()
                  + "; a token rotate after that removes it.");
    }
    SigningKeys.Key current = rotation.keys().signingKey(now);
    SigningKeys.Key added = rotation.added();
    SigningKeys.Key waiting = rotation.waiting();
    if (added != null) {
      context
          .out()
          .println(
              "Added next key "
                  + added.kid()
                  + ": it is published now and signs from "
                  + added.signsFrom()
                  + ". Key "
                  + current.kid()
                  + " signs until then.");
    } else if (waiting != null) {
      context
          .out()
          .println(
              "No key added: the next key "
                  + waiting.kid()
                  + " is already published and signs from "
                  + waiting.signsFrom()
                  + ".");
    }
  }
}
