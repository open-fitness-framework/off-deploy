package org.openfitnessframework.off.deploy.token;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The deployment folder's {@code accounts.yaml}: a mapping with exactly the key {@code accounts},
 * holding a list of accounts with {@code id}, {@code roles} and optionally {@code org}, {@code
 * label} and {@code removed}.
 *
 * <p>Reading checks every rule and reports all problems at once, each naming the account and the
 * rule. {@link #content()} writes the file again, keeping the comment lines at its top.
 */
public final class Accounts {

  /** The comment written at the top of a file that has none. */
  public static final String DEFAULT_HEADER =
      """
      # Accounts of the token server: who may get tokens for which service.
      # Add accounts with off-deploy client add; see the operator guide.
      """;

  private static final YAMLMapper MAPPER =
      YAMLMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

  private static final Set<String> KEYS = Set.of("id", "org", "roles", "label", "removed");

  private final String header;
  private final List<Account> accounts;

  private Accounts(String header, List<Account> accounts) {
    this.header = header;
    this.accounts = List.copyOf(accounts);
  }

  /**
   * Reads and checks the accounts file.
   *
   * @param file the accounts file
   * @return the accounts
   * @throws TokenFileException if the file is missing, unreadable or breaks a rule; {@link
   *     TokenFileException#problems()} lists every rule broken
   */
  public static Accounts read(Path file) throws TokenFileException {
    return parse(TokenFiles.read(file, "accounts"), file.toString());
  }

  /**
   * Checks the accounts file, see {@link #read(Path)}.
   *
   * @param file the accounts file
   * @return the number of accounts, removed ones included
   * @throws TokenFileException if the file is missing, unreadable or breaks a rule
   */
  public static int check(Path file) throws TokenFileException {
    return read(file).all().size();
  }

  /**
   * Parses and checks the content of an accounts file.
   *
   * @param bytes the content
   * @param name the file's name for messages
   * @return the accounts
   * @throws TokenFileException if the content breaks a rule
   */
  public static Accounts parse(byte[] bytes, String name) throws TokenFileException {
    JsonNode root;
    try {
      root = MAPPER.readTree(bytes);
    } catch (JacksonException e) {
      throw invalid(name, List.of("it is not valid YAML"));
    }
    if (root == null || !root.isObject()) {
      throw invalid(name, List.of("it must be a mapping with the key \"accounts\""));
    }
    for (String key : root.propertyNames()) {
      if (!key.equals("accounts")) {
        throw invalid(name, List.of("\"" + key + "\" is not a known key"));
      }
    }
    JsonNode list = root.get("accounts");
    if (list == null || !list.isArray()) {
      throw invalid(name, List.of("\"accounts\" must be a list"));
    }
    List<String> problems = new ArrayList<>();
    List<Account> accounts = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    for (int i = 0; i < list.size(); i++) {
      Account account = account(i + 1, list.get(i), problems);
      if (account != null && !ids.add(account.id())) {
        problems.add(
            "account " + (i + 1) + " (" + account.id() + "): the id is used by an earlier account");
      } else if (account != null) {
        accounts.add(account);
      }
    }
    if (!problems.isEmpty()) {
      throw invalid(name, problems);
    }
    return new Accounts(header(new String(bytes, StandardCharsets.UTF_8)), accounts);
  }

  private static TokenFileException invalid(String name, List<String> problems) {
    return new TokenFileException(
        "the accounts file " + name + " is not valid: " + String.join("; ", problems), problems);
  }

  private static @Nullable Account account(int position, JsonNode node, List<String> problems) {
    if (!node.isObject()) {
      problems.add("account " + position + ": it must be a mapping with id and roles");
      return null;
    }
    JsonNode idNode = node.get("id");
    String id = idNode != null && idNode.isString() ? idNode.asString() : null;
    String where = "account " + position + (Account.validId(id) ? " (" + id + ")" : "") + ": ";
    int before = problems.size();
    for (String key : node.propertyNames()) {
      if (!KEYS.contains(key)) {
        problems.add(
            where + "\"" + key + "\" is not a known key (known: id, org, roles, label, removed)");
      }
    }
    if (!Account.validId(id)) {
      problems.add(where + "\"id\" must be 1 to 64 characters of a-z, 0-9, '.', '_' and '-'");
    }
    String org = null;
    JsonNode orgNode = node.get("org");
    if (orgNode != null) {
      org = orgNode.isString() ? orgNode.asString() : null;
      if (!Account.validId(org)) {
        problems.add(where + "\"org\" must be 1 to 64 characters of a-z, 0-9, '.', '_' and '-'");
      }
    }
    List<Role> roles = roles(node.get("roles"), where, problems);
    String label = null;
    JsonNode labelNode = node.get("label");
    if (labelNode != null) {
      if (!labelNode.isString()) {
        problems.add(where + "\"label\" must be text");
      } else {
        label = labelNode.asString();
        String broken = Account.labelProblem(label, roles);
        if (broken != null) {
          problems.add(where + "\"label\" must " + broken);
        }
      }
    }
    boolean removed = false;
    JsonNode removedNode = node.get("removed");
    if (removedNode != null) {
      if (!removedNode.isBoolean()) {
        problems.add(where + "\"removed\" must be true or false");
      } else {
        removed = removedNode.asBoolean();
      }
    }
    if (problems.size() > before || id == null) {
      return null;
    }
    return new Account(id, org, roles, label, removed);
  }

  private static List<Role> roles(@Nullable JsonNode node, String where, List<String> problems) {
    String rule =
        "\"roles\" must be a non-empty list of "
            + String.join(", ", java.util.Arrays.stream(Role.values()).map(Role::id).toList());
    if (node == null || !node.isArray() || node.isEmpty()) {
      problems.add(where + rule);
      return List.of();
    }
    List<Role> roles = new ArrayList<>();
    for (JsonNode element : node) {
      Optional<Role> role = element.isString() ? Role.fromId(element.asString()) : Optional.empty();
      if (role.isEmpty()) {
        problems.add(
            where
                + (element.isString() ? element.asString() : "an entry")
                + " is not a role; "
                + rule);
      } else if (roles.contains(role.get())) {
        problems.add(where + "the role " + role.get().id() + " is listed twice");
      } else {
        roles.add(role.get());
      }
    }
    return roles;
  }

  private static String header(String text) {
    StringBuilder header = new StringBuilder();
    for (String line : text.split("\r?\n", -1)) {
      if (!line.startsWith("#")) {
        break;
      }
      header.append(line).append('\n');
    }
    return header.toString();
  }

  /**
   * Every account in the order of the file, removed ones included.
   *
   * @return the accounts
   */
  public List<Account> all() {
    return accounts;
  }

  /**
   * The account with the given id, removed or not.
   *
   * @param id the id
   * @return the account, or empty
   */
  public Optional<Account> find(String id) {
    return accounts.stream().filter(a -> a.id().equals(id)).findFirst();
  }

  /**
   * The ids of the accounts that are not removed.
   *
   * @return the ids, in the order of the file
   */
  public List<String> activeIds() {
    return accounts.stream().filter(a -> !a.removed()).map(Account::id).toList();
  }

  /**
   * The accounts with one more at the end.
   *
   * @param account the new account; its id must not be used yet
   * @return the new accounts
   * @throws IllegalArgumentException if the id is used
   */
  public Accounts with(Account account) {
    if (find(account.id()).isPresent()) {
      throw new IllegalArgumentException("the id " + account.id() + " is used");
    }
    List<Account> list = new ArrayList<>(accounts);
    list.add(account);
    return new Accounts(header, list);
  }

  /**
   * The accounts with one account replaced by a tombstone.
   *
   * @param id the account's id
   * @return the new accounts
   */
  public Accounts withRemoved(String id) {
    List<Account> list = new ArrayList<>();
    for (Account account : accounts) {
      list.add(account.id().equals(id) ? account.asRemoved() : account);
    }
    return new Accounts(header, list);
  }

  /**
   * The file content: the comment lines from the top of the read file (or {@link #DEFAULT_HEADER})
   * and every account with its keys in the order id, org, roles, label, removed.
   *
   * @return the content in UTF-8
   */
  public byte[] content() {
    StringBuilder text = new StringBuilder(header.isEmpty() ? DEFAULT_HEADER : header);
    if (accounts.isEmpty()) {
      text.append("accounts: []\n");
      return text.toString().getBytes(StandardCharsets.UTF_8);
    }
    text.append("accounts:\n");
    for (Account account : accounts) {
      text.append("  - id: ").append(quote(account.id())).append('\n');
      String org = account.org();
      if (org != null) {
        text.append("    org: ").append(quote(org)).append('\n');
      }
      text.append("    roles: [")
          .append(String.join(", ", account.roles().stream().map(r -> quote(r.id())).toList()))
          .append("]\n");
      String label = account.label();
      if (label != null) {
        text.append("    label: ").append(quote(label)).append('\n');
      }
      if (account.removed()) {
        text.append("    removed: true\n");
      }
    }
    return text.toString().getBytes(StandardCharsets.UTF_8);
  }

  /** A YAML double-quoted scalar; labels hold no control characters (checked when read). */
  private static String quote(String value) {
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }

  /**
   * An empty accounts file with {@link #DEFAULT_HEADER}.
   *
   * @return the accounts
   */
  public static Accounts empty() {
    return new Accounts("", List.of());
  }

  /**
   * Accounts from a list, for tests and tools.
   *
   * @param accounts the accounts; ids must be unique
   * @return the accounts
   */
  public static Accounts of(List<Account> accounts) {
    Accounts result = empty();
    for (Account account : accounts) {
      result = result.with(account);
    }
    return result;
  }
}
