package org.openfitnessframework.off.deploy.cli.pack;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;

/** Small helpers for JSON documents and digests. */
final class Documents {

  /** The largest descriptor, definition or profile: the OFC's limit. */
  static final int MAX_BYTES = 1024 * 1024;

  private static final Pattern ID = Pattern.compile("[\\x21-\\x7e]{1,2048}");
  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

  private Documents() {}

  /** The object, or null if the bytes are not one strict JSON object. */
  static @Nullable JsonObject object(byte[] bytes) {
    Validation<JsonValue> parsed = OffJson.parse(bytes);
    return parsed.isValid() && parsed.value() instanceof JsonObject object ? object : null;
  }

  /** The {@code id} of a definition or profile, or null if it has none that can be printed. */
  static @Nullable String id(byte[] bytes) {
    JsonObject object = object(bytes);
    return object != null
            && object.get("id").orElse(null) instanceof JsonString id
            && validId(id.value())
        ? id.value()
        : null;
  }

  static boolean validId(String id) {
    return ID.matcher(id).matches();
  }

  static boolean validSha256(String text) {
    return SHA256.matcher(text).matches();
  }

  static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  static String sha256(byte[] bytes) {
    return HexFormat.of().formatHex(sha256().digest(bytes));
  }
}
