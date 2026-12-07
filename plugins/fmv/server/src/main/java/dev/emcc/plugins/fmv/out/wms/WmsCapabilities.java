package dev.emcc.plugins.fmv.out.wms;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.http.HttpCall;
import dev.emcc.sdk.http.HttpResult;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.xml.parsers.DocumentBuilder;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXParseException;

/**
 * A WMS server's capabilities for the source's drawn fields (M10 F9, brief section 11 function 37):
 * the named layers (name, title, the CRSs each offers, those of its parents included) and the
 * GetMap formats. Asked of the <b>saved</b> address only (ADR-0030); read as function 33 reads XML,
 * with no DTD and no external entity. Pure: no I/O, no state.
 */
public final class WmsCapabilities {

  /** The largest answer read: the SDK's highest. */
  public static final int MAX_BYTES = HttpCall.MAX_RESPONSE_BYTES;

  /** The most layers kept: a server with more lists the first. */
  public static final int MAX_LAYERS = 2_000;

  private WmsCapabilities() {}

  /** One named layer. */
  public record Layer(String name, String title, List<String> crs) {
    public Layer {
      crs = List.copyOf(crs);
    }

    JsonObject json() {
      return JsonObject.builder().put("name", JsonString.of(name)).put("title", JsonString.of(title))
          .put("crs", new JsonArray(crs.stream().map(c -> (JsonValue) JsonString.of(c)).toList())).build();
    }
  }

  /** What a server offers, from which address, and when it was asked. */
  public record Offer(String url, Instant at, List<Layer> layers, List<String> formats) {
    public Offer {
      layers = List.copyOf(layers);
      formats = List.copyOf(formats);
    }

    public JsonObject json() {
      return JsonObject.builder().put("url", JsonString.of(url)).put("at", JsonString.of(at.toString()))
          .put("layers", new JsonArray(layers.stream().map(l -> (JsonValue) l.json()).toList()))
          .put("formats", new JsonArray(formats.stream().map(f -> (JsonValue) JsonString.of(f)).toList())).build();
    }
  }

  /** The answer, or why there is none. */
  public sealed interface Result {
    record Ok(Offer offer) implements Result {}

    record Failed(String reason) implements Result {}
  }

  /** The WMS 1.3.0 GetCapabilities request of a server's address (without parameters, the saved one). */
  public static URI request(String url) {
    return URI.create(url + "?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetCapabilities");
  }

  /** Reads a GetCapabilities call's answer; the reasons are function 33's where they apply. */
  public static Result read(HttpResult result, String url, @Nullable String token, Instant at) {
    return switch (result) {
      case HttpResult.TimedOut t -> new Result.Failed("server not reached");
      case HttpResult.Failed f when f.reason().contains("larger than") -> new Result.Failed("capabilities over " + MAX_BYTES / (1024 * 1024) + " MiB");
      case HttpResult.Failed f when f.reason().startsWith("no credential") -> new Result.Failed("no credential " + token + " on this server");
      case HttpResult.Failed f when f.reason().contains("redirect") -> new Result.Failed("the server redirects (not followed)");
      case HttpResult.Failed f -> new Result.Failed("server not reached");
      case HttpResult.Response r -> response(r, url, token, at);
    };
  }

  private static Result response(HttpResult.Response r, String url, @Nullable String token, Instant at) {
    Bytes body = r.body();
    if (body.size() > 0 && ServiceExceptions.read(body) instanceof ServiceExceptions.Read.Report rep) {
      String text = ((rep.code() == null ? "" : rep.code() + " ") + rep.text()).strip();
      return new Result.Failed("service exception" + (text.isEmpty() ? "" : ": " + ServiceExceptions.clean(text, ServiceExceptions.MAX_TEXT)));
    }
    if (r.status() == 401 || r.status() == 403) {
      return new Result.Failed("HTTP " + r.status() + (token != null ? " (token " + token + ")" : " (no token set)"));
    }
    if (r.status() != 200) {
      return new Result.Failed("HTTP " + r.status());
    }
    return parse(body.toArray(), url, at);
  }

  /** The layers and formats of a capabilities document (1.3.0's {@code CRS}, 1.1.1's {@code SRS}). */
  static Result parse(byte[] bytes, String url, Instant at) {
    if (bytes.length > MAX_BYTES) {
      return new Result.Failed("capabilities over " + MAX_BYTES / (1024 * 1024) + " MiB");
    }
    if (ServiceExceptions.hasDtd(bytes)) {
      return new Result.Failed("not WMS capabilities (XML with a DTD, refused)");
    }
    Element root;
    try {
      DocumentBuilder parser = ServiceExceptions.parser();
      root = parser.parse(new InputSource(new ByteArrayInputStream(bytes))).getDocumentElement();
    } catch (SAXParseException e) {
      return new Result.Failed(String.valueOf(e.getMessage()).contains("DOCTYPE") ? "not WMS capabilities (XML with a DTD, refused)" : "not WMS capabilities");
    } catch (Exception e) {
      return new Result.Failed("not WMS capabilities");
    }
    String rootName = root == null ? "" : ServiceExceptions.name(root);
    if (!rootName.equals("WMS_Capabilities") && !rootName.equals("WMT_MS_Capabilities")) {
      return new Result.Failed("not WMS capabilities");
    }
    Element capability = child(root, "Capability");
    if (capability == null) {
      return new Result.Failed("not WMS capabilities (no Capability)");
    }
    List<String> formats = new ArrayList<>();
    Element request = child(capability, "Request");
    Element getMap = request == null ? null : child(request, "GetMap");
    if (getMap != null) {
      for (Element f : children(getMap, "Format")) {
        String text = ServiceExceptions.clean(f.getTextContent(), 64);
        if (!text.isEmpty() && !formats.contains(text)) {
          formats.add(text);
        }
      }
    }
    List<Layer> layers = new ArrayList<>();
    Element top = child(capability, "Layer");
    if (top != null) {
      layers(top, new LinkedHashSet<>(), layers);
    }
    return new Result.Ok(new Offer(url, at, layers, formats));
  }

  /** A layer and its sublayers, each named one with its CRSs and those it inherits. */
  private static void layers(Element layer, Set<String> inherited, List<Layer> out) {
    Set<String> crs = new LinkedHashSet<>(inherited);
    for (Element c : children(layer, "CRS")) {
      crs.add(ServiceExceptions.clean(c.getTextContent(), 64));
    }
    for (Element c : children(layer, "SRS")) {
      crs.add(ServiceExceptions.clean(c.getTextContent(), 64));
    }
    Element name = child(layer, "Name");
    if (name != null && out.size() < MAX_LAYERS) {
      String n = ServiceExceptions.clean(name.getTextContent(), 256);
      Element title = child(layer, "Title");
      if (!n.isEmpty()) {
        out.add(new Layer(n, title == null ? n : ServiceExceptions.clean(title.getTextContent(), 256), List.copyOf(crs)));
      }
    }
    for (Element sub : children(layer, "Layer")) {
      layers(sub, crs, out);
    }
  }

  private static @Nullable Element child(Element parent, String name) {
    for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
      if (n instanceof Element e && name.equals(ServiceExceptions.name(e))) {
        return e;
      }
    }
    return null;
  }

  private static List<Element> children(Element parent, String name) {
    List<Element> out = new ArrayList<>();
    for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
      if (n instanceof Element e && name.equals(ServiceExceptions.name(e))) {
        out.add(e);
      }
    }
    return out;
  }
}
