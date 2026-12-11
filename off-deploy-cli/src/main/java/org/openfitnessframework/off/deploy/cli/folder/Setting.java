package org.openfitnessframework.off.deploy.cli.folder;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A setting in the deployment folder's {@code .env}, registered by the feature that reads it.
 *
 * @param name the key, {@code UPPER_SNAKE_CASE}
 * @param group the comment heading it is written under
 * @param description what it does, one sentence
 * @param defaultValue the value {@code setup} writes when the setting is missing; may be empty
 * @param defaultText what the comment says about the default
 * @param example an example value for the comment
 * @param rule checks a value that is not empty
 * @param required whether an empty value is an error
 * @param derivedDefault computes the default from the other settings, or null to use {@code
 *     defaultValue}
 */
public record Setting(
    String name,
    SettingsGroup group,
    String description,
    String defaultValue,
    String defaultText,
    String example,
    ValueRule rule,
    boolean required,
    @Nullable DerivedDefault derivedDefault) {

  private static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9]*(_[A-Z0-9]+)*");

  /** Checks one value of a setting. */
  @FunctionalInterface
  public interface ValueRule {
    /**
     * Checks a value.
     *
     * @param value the value, not empty
     * @return the rule the value breaks, as a phrase completing "it must …", or null if it is valid
     */
    @Nullable String broken(String value);
  }

  /** Computes a default from the other settings. */
  @FunctionalInterface
  public interface DerivedDefault {
    /**
     * Computes the default.
     *
     * @param values the values of the other settings as {@code setup} writes them; empty when unset
     * @return the default
     */
    String compute(java.util.Map<String, String> values);
  }

  /**
   * A setting whose default does not depend on other settings.
   *
   * @param name the key, {@code UPPER_SNAKE_CASE}
   * @param group the comment heading it is written under
   * @param description what it does, one sentence
   * @param defaultValue the value {@code setup} writes when the setting is missing; may be empty
   * @param defaultText what the comment says about the default
   * @param example an example value for the comment
   * @param rule checks a value that is not empty
   * @param required whether an empty value is an error
   */
  public Setting(
      String name,
      SettingsGroup group,
      String description,
      String defaultValue,
      String defaultText,
      String example,
      ValueRule rule,
      boolean required) {
    this(name, group, description, defaultValue, defaultText, example, rule, required, null);
  }

  /**
   * The default {@code setup} writes.
   *
   * @param values the values of the other settings; empty when unset
   * @return the default
   */
  public String defaultFor(java.util.Map<String, String> values) {
    DerivedDefault derived = derivedDefault;
    return derived == null ? defaultValue : derived.compute(values);
  }

  /** Checks the fields. */
  public Setting {
    if (!NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("a setting name must be UPPER_SNAKE_CASE: " + name);
    }
    for (String text : new String[] {description, defaultValue, defaultText, example}) {
      if (text.contains("\n") || text.contains("\r")) {
        throw new IllegalArgumentException("the texts of " + name + " must be one line each");
      }
    }
    if (description.isBlank() || example.isBlank()) {
      throw new IllegalArgumentException(name + " needs a description and an example");
    }
  }

  /**
   * An optional setting whose comment shows its default value.
   *
   * @param name the key
   * @param group the group
   * @param description what it does
   * @param defaultValue the default, may be empty
   * @param example an example value
   * @param rule checks a value that is not empty
   * @return the setting
   */
  public static Setting optional(
      String name,
      SettingsGroup group,
      String description,
      String defaultValue,
      String example,
      ValueRule rule) {
    return new Setting(
        name,
        group,
        description,
        defaultValue,
        defaultValue.isEmpty() ? "empty" : defaultValue,
        example,
        rule,
        false);
  }

  /**
   * Whether a value breaks the rules of this setting.
   *
   * @param value the value
   * @return the rule broken, or null
   */
  @Nullable String check(String value) {
    if (value.isEmpty()) {
      return required ? "have a value" : null;
    }
    return rule.broken(value);
  }
}
