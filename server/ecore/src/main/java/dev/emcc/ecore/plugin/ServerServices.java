package dev.emcc.ecore.plugin;

import dev.emcc.ecore.json.InvalidDocumentException;
import dev.emcc.ecore.json.Problem;
import dev.emcc.sdk.service.Services;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * A manifest's {@code serverServices} (SDK and data model 1.14.0, CR-0067 part 1, ADR-0071 points 2
 * and 3): the services the plugin provides to other plugins' server parts, and the ones it uses.
 * The manifest schema checks their shape; {@link #parse} checks model rule 25 and compiles each
 * request and answer schema once, when the manifest is read.
 *
 * <p>The limits are the SDK's {@link Services} (CR-0067 part 2), named here for ECore's own code.
 *
 * @param provides the services it provides, each name once
 * @param uses the services it uses, each id once, never its own
 */
public record ServerServices(List<Provided> provides, List<Used> uses) {

  /** A manifest without the key. */
  public static final ServerServices NONE = new ServerServices(List.of(), List.of());

  /** The shortest timeout of an ask. */
  public static final Duration MIN_TIMEOUT = Services.MIN_TIMEOUT;
  /** The longest timeout of an ask. */
  public static final Duration MAX_TIMEOUT = Services.MAX_TIMEOUT;
  /** The most bytes of a request's or an answer's JSON, as compact UTF-8. */
  public static final int MAX_JSON_BYTES = Services.MAX_JSON_BYTES;
  /** The most outstanding asks from one asker to one service. */
  public static final int MAX_OUTSTANDING = Services.MAX_OUTSTANDING;
  /** The most {@code requestBytes} a provider may declare. */
  public static final int MAX_REQUEST_BYTES = Services.MAX_REQUEST_BYTES;
  /** The most {@code answerBytes} a provider may declare. */
  public static final int MAX_ANSWER_BYTES = Services.MAX_ANSWER_BYTES;
  /** The most services one plugin provides. */
  public static final int MAX_PROVIDED = Services.MAX_PROVIDED;
  /** The most services one plugin uses. */
  public static final int MAX_USED = Services.MAX_USED;
  /** The most characters of a provider's refusal that reach the asker. */
  public static final int MAX_REASON = Services.MAX_REASON;
  /** The most bytes of a request or answer schema, as compact UTF-8 JSON (model rule 25). */
  public static final int MAX_SCHEMA_BYTES = 65_536;

  /** A service id: a plugin id, one dot, a name. */
  static final Pattern ID = Pattern.compile("^[a-z][a-z0-9]*(-[a-z0-9]+)*\\.[a-z][a-z0-9]*(-[a-z0-9]+)*$");

  public ServerServices {
    provides = List.copyOf(provides);
    uses = List.copyOf(uses);
  }

  /**
   * A service the plugin provides: its id is {@code <plugin-id>.<name>}.
   *
   * @param requestBytes the most bytes a request may carry beside its JSON (0: none)
   * @param answerBytes the most bytes an answer may carry beside its JSON (0: none)
   */
  public record Provided(String id, String name, String version, String title, String description, JsonNode request,
      JsonNode answer, PayloadSchema requestSchema, PayloadSchema answerSchema, int requestBytes, int answerBytes) {}

  /** A service the plugin uses: the provider's id, the versions it accepts (npm semver) and why. */
  public record Used(String service, String version, String reason) {}

  /** Its provided service of {@code name}, if it declares one. */
  public Optional<Provided> provided(String name) {
    return provides.stream().filter(p -> p.name().equals(name)).findFirst();
  }

  /** Its use of the service {@code id}, if it declares one. */
  public Optional<Used> use(String id) {
    return uses.stream().filter(u -> u.service().equals(id)).findFirst();
  }

  /** The plugin id of a well-formed service id. */
  static String providerOf(String serviceId) {
    return serviceId.substring(0, serviceId.indexOf('.'));
  }

  /**
   * The manifest's {@code serverServices}, which the schema has checked, with model rule 25: each
   * name once in {@code provides}, each service once in {@code uses}, no use of the plugin's own id,
   * and each request and answer schema self-contained, compilable under draft 2020-12 and at most
   * {@link #MAX_SCHEMA_BYTES}. A use whose provider is missing never refuses the manifest (it is soft).
   *
   * @throws InvalidDocumentException if it breaks the rule
   */
  static ServerServices parse(String pluginId, @Nullable JsonNode node) {
    if (node == null) {
      return NONE;
    }
    List<Provided> provides = new ArrayList<>();
    Set<String> names = new HashSet<>();
    JsonNode provided = node.get("provides");
    if (provided != null) {
      int i = 0;
      for (JsonNode p : provided) {
        String at = "/serverServices/provides/" + i;
        String name = p.get("name").asString();
        if (!names.add(name)) {
          throw refused(at + "/name", "the service " + name + " is provided twice");
        }
        String id = pluginId + "." + name;
        provides.add(new Provided(id, name, p.get("version").asString(), p.get("title").asString(), p.get("description").asString(),
            p.get("request"), p.get("answer"), schema(id, "request", p.get("request"), at), schema(id, "answer", p.get("answer"), at),
            bytes(p, "requestBytes"), bytes(p, "answerBytes")));
        i++;
      }
    }
    List<Used> uses = new ArrayList<>();
    Set<String> used = new HashSet<>();
    JsonNode using = node.get("uses");
    if (using != null) {
      int i = 0;
      for (JsonNode u : using) {
        String at = "/serverServices/uses/" + i + "/service";
        String service = u.get("service").asString();
        if (!used.add(service)) {
          throw refused(at, "the service " + service + " is used twice");
        }
        if (ID.matcher(service).matches() && providerOf(service).equals(pluginId)) {
          throw refused(at, "the plugin uses its own service " + service + "; it reaches its own workers directly");
        }
        uses.add(new Used(service, u.get("version").asString(), u.get("reason").asString()));
        i++;
      }
    }
    return new ServerServices(provides, uses);
  }

  private static int bytes(JsonNode p, String name) {
    return p.has(name) ? p.get(name).intValue() : 0;
  }

  private static PayloadSchema schema(String id, String which, JsonNode schema, String at) {
    int size = schema.toString().getBytes(StandardCharsets.UTF_8).length;
    if (size > MAX_SCHEMA_BYTES) {
      throw refused(at + "/" + which, "the " + which + " schema of " + id + " is " + size + " bytes, at most "
          + MAX_SCHEMA_BYTES + " (model rule 25)");
    }
    try {
      return PayloadSchema.compile("urn:emc2:server-service:" + id + ":" + which, "the " + which + " schema of " + id,
          "model rule 25", schema);
    } catch (IllegalArgumentException e) {
      throw refused(at + "/" + which, e.getMessage());
    }
  }

  private static InvalidDocumentException refused(String path, String problem) {
    return new InvalidDocumentException("invalid server service", List.of(new Problem(path, problem)));
  }
}
