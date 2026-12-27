package dev.emcc.plugins.terrain;

import dev.emcc.sdk.Bytes;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DeclHandler;

/**
 * What the WMS capabilities say that {@code terrain} needs (the brief's function 14, ADR-0070 point 3):
 * the named layers with the CRSs they offer (their own and inherited ones), their bounds and the
 * formats of {@code GetMap}, and which layer, CRS and bounds a setting then uses. Read with the JDK's
 * parser with DTDs and external entities off: a bare DOCTYPE is accepted (GeoServer's 1.1.1 sends one),
 * one that declares anything is refused, and nothing is fetched to read the document.
 */
final class WmsCapabilities {

  /** More layers than any real server has; a bigger document is refused. */
  static final int MAX_LAYERS = 10_000;
  private static final int MAX_DEPTH = 64;
  /**
   * The most CRS codes one layer may list (SEC-059): GeoServer lists every EPSG code it knows, some thousands, so the limit is well above that; a layer
   * over it is refused. What a layer keeps is far less (below), so memory does not depend on it.
   */
  static final int MAX_CODES_PER_LAYER = 20_000;
  /** The most codes beside those of the setting that a layer keeps, for the panel's list. */
  static final int MAX_OTHER_CODES = 32;
  /** The most bytes of capabilities that are read (SEC-059): real documents are a few hundred kilobytes, and the HTTP limit is 16 MiB. */
  static final int MAX_BODY = 4 * 1024 * 1024;
  /** The longest text of one CRS element: {@link #MAX_CODES_PER_LAYER} codes of 64 characters at most. */
  private static final int MAX_CODES_TEXT = MAX_CODES_PER_LAYER * 65;
  /** The format {@code terrain} asks for. */
  static final String FORMAT = "application/bil32";

  private WmsCapabilities() {}

  /** A document that cannot be used, with the reason for the status. */
  static final class Unreadable extends Exception {
    private static final long serialVersionUID = 1L;

    Unreadable(String message) {
      super(message);
    }

    Unreadable(String message, Throwable cause) {
      super(message, cause);
    }
  }

  /**
   * A named layer.
   *
   * @param crs the CRS codes it offers, upper case, its own and inherited ones: all of those that the setting's {@code crsCodes} name, and at most
   *     {@link #MAX_OTHER_CODES} others (SEC-059); a layer that adds none shares its parent's list
   * @param boxes its {@code BoundingBox}es by CRS code, of the setting's codes only, each {@code {minX, minY, maxX, maxY}} with x east and y north whatever the CRS's axis order
   * @param geo its geographic bounds {@code {west, south, east, north}}, or {@code null}
   */
  record Layer(String name, String title, List<String> crs, Map<String, double[]> boxes, double @Nullable [] geo) {}

  /** A document read: the layers, the formats of {@code GetMap} and the version it says. */
  record Parsed(List<Layer> layers, List<String> formats, String version) {}

  /**
   * The layers, in the document's order, a parent before its children. {@code wanted} are the setting's {@code crsCodes} (upper case): a
   * layer keeps those it offers and a few others, so memory grows with the layers, not with layers times codes (SEC-059).
   */
  static Parsed parse(Bytes body, String requestedVersion, Collection<String> wanted) throws Unreadable {
    if (body.size() > MAX_BODY) {
      throw new Unreadable("the capabilities are larger than " + (MAX_BODY >> 20) + " MiB");
    }
    Document document = read(body);
    Element root = document.getDocumentElement();
    String rootName = local(root);
    if (rootName.equals("ServiceExceptionReport")) {
      throw new Unreadable("the server answered a service exception: " + BilTile.abbreviate(root.getTextContent().replaceAll("\\s+", " ").strip(), 200));
    }
    if (!rootName.equals("WMS_Capabilities") && !rootName.equals("WMT_MS_Capabilities")) {
      throw new Unreadable("not a WMS capabilities document (" + rootName + ")");
    }
    String version = root.getAttribute("version").isEmpty() ? requestedVersion : root.getAttribute("version");
    boolean v130 = !version.startsWith("1.1");
    @Nullable Element capability = child(root, "Capability");
    @Nullable Element top = capability == null ? null : child(capability, "Layer");
    List<Layer> layers = new ArrayList<>();
    if (top != null) {
      Set<String> wantedUpper = new LinkedHashSet<>();
      for (String code : wanted) {
        wantedUpper.add(code.toUpperCase(Locale.ROOT));
      }
      walk(top, new Inherited(new Codes(wantedUpper), Map.of(), null), v130, layers, 0);
    }
    List<String> formats = new ArrayList<>();
    @Nullable Element request = capability == null ? null : child(capability, "Request");
    @Nullable Element getMap = request == null ? null : child(request, "GetMap");
    if (getMap != null) {
      for (Node n = getMap.getFirstChild(); n != null; n = n.getNextSibling()) {
        if (n instanceof Element e && local(e).equals("Format")) {
          formats.add(e.getTextContent().strip());
        }
      }
    }
    return new Parsed(List.copyOf(layers), List.copyOf(formats), version);
  }

  private record Inherited(Codes crs, Map<String, double[]> boxes, double @Nullable [] geo) {}

  /**
   * The codes a layer keeps: those of the setting that it offers, and at most {@link #MAX_OTHER_CODES} others. Immutable once a layer is
   * done, so a child that adds none shares it.
   */
  private static final class Codes {
    private final Set<String> wanted;
    private final Set<String> offered;
    private final Set<String> others;
    private List<String> list;

    Codes(Set<String> wanted) {
      this(wanted, new LinkedHashSet<>(), new LinkedHashSet<>());
    }

    private Codes(Set<String> wanted, Set<String> offered, Set<String> others) {
      this.wanted = wanted;
      this.offered = offered;
      this.others = others;
    }

    Codes copy() {
      return new Codes(wanted, new LinkedHashSet<>(offered), new LinkedHashSet<>(others));
    }

    void add(String code) {
      if (wanted.contains(code)) {
        offered.add(code);
      } else if (others.size() < MAX_OTHER_CODES) {
        others.add(code);
      }
    }

    /** The codes in order: the setting's first. */
    List<String> list() {
      if (list == null) {
        List<String> out = new ArrayList<>(offered);
        out.addAll(others);
        list = List.copyOf(out);
      }
      return list;
    }
  }

  private static void walk(Element layer, Inherited from, boolean v130, List<Layer> out, int depth) throws Unreadable {
    if (depth > MAX_DEPTH) {
      throw new Unreadable("the layers are nested deeper than " + MAX_DEPTH);
    }
    Codes crs = from.crs(); // shared until this layer adds a code of its own
    boolean ownCodes = false;
    int codeCount = 0;
    Map<String, double[]> boxes = from.boxes();
    boolean ownBoxes = false;
    double[] geo = from.geo();
    @Nullable String name = null;
    @Nullable String title = null;
    for (Node n = layer.getFirstChild(); n != null; n = n.getNextSibling()) {
      if (!(n instanceof Element e)) {
        continue;
      }
      switch (local(e)) {
        case "Name" -> name = e.getTextContent().strip();
        case "Title" -> title = e.getTextContent().strip();
        case "CRS", "SRS" -> {
          String text = e.getTextContent().strip();
          if (text.length() > MAX_CODES_TEXT) {
            throw new Unreadable("a layer lists more than " + MAX_CODES_PER_LAYER + " CRS codes");
          }
          for (String code : text.split("\\s+")) {
            if (code.isEmpty()) {
              continue;
            }
            if (++codeCount > MAX_CODES_PER_LAYER) {
              throw new Unreadable("a layer lists more than " + MAX_CODES_PER_LAYER + " CRS codes");
            }
            if (!ownCodes) {
              crs = crs.copy();
              ownCodes = true;
            }
            crs.add(code.toUpperCase(Locale.ROOT));
          }
        }
        case "BoundingBox" -> {
          String code = (e.hasAttribute("CRS") ? e.getAttribute("CRS") : e.getAttribute("SRS")).strip().toUpperCase(Locale.ROOT);
          double[] box = box(e);
          if (!code.isEmpty() && box != null && crs.wanted.contains(code)) {
            if (!ownBoxes) {
              boxes = new LinkedHashMap<>(boxes);
              ownBoxes = true;
            }
            WmsGrid.@Nullable Crs known = WmsGrid.Crs.of(code);
            // WMS 1.3.0 lists EPSG:4326's latitude first and EPSG:3006's northing first: x east and y north is the form kept here
            boxes.put(code, known != null && known.yFirst(v130 ? WmsSettings.V130 : WmsSettings.V111) ? new double[] {box[1], box[0], box[3], box[2]} : box);
          }
        }
        case "EX_GeographicBoundingBox" -> {
          double west = number(child(e, "westBoundLongitude"));
          double east = number(child(e, "eastBoundLongitude"));
          double south = number(child(e, "southBoundLatitude"));
          double north = number(child(e, "northBoundLatitude"));
          if (!Double.isNaN(west + east + south + north)) {
            geo = new double[] {west, south, east, north};
          }
        }
        case "LatLonBoundingBox" -> {
          double[] box = box(e);
          if (box != null) {
            geo = box;
          }
        }
        default -> { }
      }
    }
    if (name != null && !name.isEmpty()) {
      if (out.size() >= MAX_LAYERS) {
        throw new Unreadable("the server lists more than " + MAX_LAYERS + " layers");
      }
      out.add(new Layer(name, title == null || title.isEmpty() ? name : title, crs.list(), ownBoxes ? Map.copyOf(boxes) : boxes, geo));
    }
    Inherited next = new Inherited(crs, ownBoxes ? Map.copyOf(boxes) : boxes, geo);
    for (Node n = layer.getFirstChild(); n != null; n = n.getNextSibling()) {
      if (n instanceof Element e && local(e).equals("Layer")) {
        walk(e, next, v130, out, depth + 1);
      }
    }
  }

  private static double @Nullable [] box(Element e) {
    double minx = attribute(e, "minx");
    double miny = attribute(e, "miny");
    double maxx = attribute(e, "maxx");
    double maxy = attribute(e, "maxy");
    return Double.isNaN(minx + miny + maxx + maxy) ? null : new double[] {minx, miny, maxx, maxy};
  }

  private static double attribute(Element e, String name) {
    try {
      return Double.parseDouble(e.getAttribute(name).strip());
    } catch (NumberFormatException ex) {
      return Double.NaN;
    }
  }

  private static double number(@Nullable Element e) {
    if (e == null) {
      return Double.NaN;
    }
    try {
      return Double.parseDouble(e.getTextContent().strip());
    } catch (NumberFormatException ex) {
      return Double.NaN;
    }
  }

  // ---------------------------------------------------------------- which layer, which CRS

  /** The layer, CRS and bounds a setting uses, or what is missing. */
  sealed interface Choice permits Chosen, Unusable {}

  /**
   * A layer that can be used.
   *
   * @param bounds the layer's box in the CRS, {@code {minX, minY, maxX, maxY}}
   * @param geo the same in longitude and latitude, {@code {west, south, east, north}}
   * @param notes what was skipped or noticed: the codes not converted or not offered, a format named otherwise
   */
  record Chosen(Layer layer, WmsGrid.Crs crs, double[] bounds, double[] geo, List<String> notes) implements Choice {}

  /** What a layer lacks, in the status's words; {@code notes} as above. */
  record Unusable(List<String> problems, List<String> notes) implements Choice {}

  /** Chooses with the setting's layer and CRS codes. */
  static Choice choose(Parsed parsed, WmsSettings settings) {
    List<String> problems = new ArrayList<>();
    List<String> notes = new ArrayList<>();
    @Nullable Layer layer = null;
    for (Layer l : parsed.layers()) {
      if (l.name().equals(settings.layer())) {
        layer = l;
        break;
      }
    }
    if (layer == null) {
      problems.add("layer not offered");
      return new Unusable(problems, notes);
    }
    WmsGrid.@Nullable Crs crs = null;
    for (String code : settings.crsCodes()) {
      WmsGrid.@Nullable Crs known = WmsGrid.Crs.of(code);
      if (known == null) {
        notes.add(code + " not converted");
      } else if (!layer.crs().contains(code)) {
        notes.add(code + " not offered");
      } else if (crs == null) {
        crs = known;
      }
    }
    if (crs == null) {
      problems.add("no usable CRS in crsCodes");
    }
    boolean exact = parsed.formats().stream().anyMatch(f -> f.equalsIgnoreCase(FORMAT));
    @Nullable String other = parsed.formats().stream().filter(f -> f.equalsIgnoreCase("image/bil") || f.equalsIgnoreCase("application/bil")).findFirst().orElse(null);
    if (!exact && other == null) {
      problems.add(FORMAT + " not offered");
    } else if (!exact) {
      // GeoServer's DDS/BIL module lists image/bil only and answers application/bil32 all the same (the ESA's sheet)
      notes.add("the server lists " + other + ", not " + FORMAT + "; " + FORMAT + " is asked for all the same");
    }
    if (crs == null || !problems.isEmpty()) {
      return new Unusable(problems, notes);
    }
    double[] bounds = layer.boxes().get(crs.code);
    double[] geo = layer.geo();
    if (bounds == null && geo != null) {
      bounds = WmsGrid.crsBoxOf(crs, geo[0], geo[1], geo[2], geo[3]);
    }
    if (geo == null && bounds != null) {
      geo = WmsGrid.lonLatBoxOf(crs, bounds[0], bounds[1], bounds[2], bounds[3]);
    }
    if (bounds == null || geo == null) {
      problems.add("the layer has no bounds");
      return new Unusable(problems, notes);
    }
    return new Chosen(layer, crs, bounds, geo, List.copyOf(notes));
  }

  /** Whether a layer offers a code of the setting's {@code crsCodes} that {@code terrain} converts (for the list of layers). */
  static boolean usable(Layer layer, WmsSettings settings) {
    for (String code : settings.crsCodes()) {
      if (WmsGrid.Crs.of(code) != null && layer.crs().contains(code)) {
        return true;
      }
    }
    return false;
  }

  // ---------------------------------------------------------------- reading the XML safely

  private static Document read(Bytes body) throws Unreadable {
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setNamespaceAware(true);
      factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      // A bare DOCTYPE is accepted, as WMS 1.1.1 servers such as GeoServer send one; its DTD is never loaded (below).
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", false);
      factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
      factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
      factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
      factory.setXIncludeAware(false);
      factory.setExpandEntityReferences(false);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      DocumentBuilder builder = factory.newDocumentBuilder();
      builder.setEntityResolver((publicId, systemId) -> {
        throw new SAXException("external entities and DTDs are never loaded");
      });
      builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler()); // fatal errors throw; nothing is printed to stderr
      refuseInternalSubset(body);
      return builder.parse(body.asInputStream());
    } catch (ParserConfigurationException e) {
      throw new IllegalStateException("the JDK's XML parser cannot be set up safely", e);
    } catch (SAXException | IOException e) {
      throw new Unreadable("the capabilities are not readable XML: " + BilTile.abbreviate(String.valueOf(e.getMessage()), 200), e);
    }
  }

  /**
   * A DOCTYPE may name an external DTD, which is never loaded, but it may not declare anything itself:
   * an internal subset with an element, attribute, notation or entity declaration is refused.
   */
  private static void refuseInternalSubset(Bytes body) throws SAXException, IOException, ParserConfigurationException {
    SAXParserFactory factory = SAXParserFactory.newInstance();
    factory.setNamespaceAware(true);
    factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", false);
    factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
    // A reference to an external parameter entity reaches the resolver, which refuses it; the document's own DTD is not asked for.
    factory.setFeature("http://xml.org/sax/features/external-parameter-entities", true);
    factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
    XMLReader reader = factory.newSAXParser().getXMLReader();
    reader.setEntityResolver((publicId, systemId) -> {
      throw new SAXException("external entities and DTDs are never loaded");
    });
    reader.setProperty("http://xml.org/sax/properties/declaration-handler", new DeclHandler() {
      @Override
      public void elementDecl(String name, String model) throws SAXException {
        throw refused();
      }

      @Override
      public void attributeDecl(String element, String attribute, String type, @Nullable String mode, @Nullable String value) throws SAXException {
        throw refused();
      }

      @Override
      public void internalEntityDecl(String name, String value) throws SAXException {
        throw refused();
      }

      @Override
      public void externalEntityDecl(String name, @Nullable String publicId, String systemId) throws SAXException {
        throw refused();
      }

      private SAXException refused() {
        return new SAXException("the DOCTYPE declares something: only a bare DOCTYPE is accepted");
      }
    });
    reader.setDTDHandler(new org.xml.sax.DTDHandler() {
      @Override
      public void notationDecl(String name, @Nullable String publicId, @Nullable String systemId) throws SAXException {
        throw new SAXException("the DOCTYPE declares something: only a bare DOCTYPE is accepted");
      }

      @Override
      public void unparsedEntityDecl(String name, @Nullable String publicId, String systemId, String notationName) throws SAXException {
        throw new SAXException("the DOCTYPE declares something: only a bare DOCTYPE is accepted");
      }
    });
    reader.parse(new InputSource(body.asInputStream()));
  }

  private static @Nullable Element child(Element parent, String name) {
    for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
      if (n instanceof Element e && local(e).equals(name)) {
        return e;
      }
    }
    return null;
  }

  private static String local(Element e) {
    String name = e.getLocalName();
    return name != null ? name : e.getTagName();
  }
}
