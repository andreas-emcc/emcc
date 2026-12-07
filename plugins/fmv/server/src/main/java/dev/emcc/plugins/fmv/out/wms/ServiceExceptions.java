package dev.emcc.plugins.fmv.out.wms;

import dev.emcc.sdk.Bytes;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * Reads an OGC {@code ServiceExceptionReport} (WMS 1.3.0, and 1.1.1's) from an answer that is no
 * image (brief section 11 function 33). <b>XML is read without DTDs and external entities</b> (S1's
 * check): an answer with a {@code DOCTYPE} or an entity is refused before it is parsed, and the
 * JDK's parser is set to refuse them too, to load nothing from outside and to resolve no entity. At
 * most {@link #MAX_BYTES}. Pure: no I/O, no state.
 */
public final class ServiceExceptions {

  /** The largest answer read as XML (function 33). */
  public static final int MAX_BYTES = 1024 * 1024;

  /** The longest exception text kept (function 33). */
  public static final int MAX_TEXT = 200;

  private ServiceExceptions() {}

  /** What an answer that is no image says. */
  public sealed interface Read {
    /** A service exception: its code (may be absent) and its text, without control characters, at most {@link #MAX_TEXT}. */
    record Report(@Nullable String code, String text) implements Read {}

    /** XML with a DTD or an entity: refused, nothing read or fetched. */
    record Refused(String why) implements Read {}

    /** Not a service exception report (not XML, or another document). */
    record Other() implements Read {}
  }

  public static Read read(Bytes body) {
    if (body.size() > MAX_BYTES) {
      return new Read.Other();
    }
    byte[] bytes = body.toArray();
    if (hasDtd(bytes)) {
      return new Read.Refused("XML with a DTD");
    }
    DocumentBuilder parser;
    try {
      parser = parser();
    } catch (Exception e) { // a parser that cannot be set so is not used: refused, and the reason says why
      return new Read.Refused("the XML parser cannot be made safe: " + e.getClass().getSimpleName());
    }
    try {
      Element root = parser.parse(new InputSource(new ByteArrayInputStream(bytes))).getDocumentElement();
      if (root == null || !"ServiceExceptionReport".equals(name(root))) {
        return new Read.Other();
      }
      for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
        if (n instanceof Element e && "ServiceException".equals(name(e))) {
          String code = e.getAttribute("code");
          return new Read.Report(code.isBlank() ? null : clean(code, 64), clean(e.getTextContent(), MAX_TEXT));
        }
      }
      return new Read.Report(null, "");
    } catch (SAXParseException e) {
      String m = String.valueOf(e.getMessage());
      return m.contains("DOCTYPE") ? new Read.Refused("XML with a DTD") : new Read.Other(); // an undeclared entity is malformed XML, not a DTD
    } catch (Exception e) {
      return new Read.Other();
    }
  }

  /** The JDK's parser set to refuse a DTD, load nothing from outside and resolve no entity; quiet. Also for the capabilities (M10 F9). */
  static DocumentBuilder parser() throws Exception {
    DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
    f.setNamespaceAware(true);
    f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    f.setFeature("http://xml.org/sax/features/external-general-entities", false);
    f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
    f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
    f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
    f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
    f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
    f.setXIncludeAware(false);
    f.setExpandEntityReferences(false);
    DocumentBuilder b = f.newDocumentBuilder();
    b.setEntityResolver((publicId, systemId) -> {
      throw new SAXException("external entity refused");
    });
    b.setErrorHandler(new ErrorHandler() { // quiet: the default prints to the console
      @Override
      public void warning(SAXParseException e) {}

      @Override
      public void error(SAXParseException e) throws SAXException {
        throw e;
      }

      @Override
      public void fatalError(SAXParseException e) throws SAXException {
        throw e;
      }
    });
    return b;
  }

  static String name(Node n) {
    return n.getLocalName() != null ? n.getLocalName() : n.getNodeName();
  }

  /** Whether the bytes, read as Latin-1, hold a {@code <!DOCTYPE} or an {@code <!ENTITY}: refused before parsing. */
  static boolean hasDtd(byte[] bytes) {
    String head = new String(bytes, StandardCharsets.ISO_8859_1);
    return head.contains("<!DOCTYPE") || head.contains("<!ENTITY");
  }

  /** Whitespace and control characters made single spaces, trimmed, cut to {@code max} characters. */
  static String clean(String s, int max) {
    String t = s.replaceAll("[\\p{Cntrl}\\s]+", " ").strip();
    return t.length() > max ? t.substring(0, max - 1) + "…" : t;
  }
}
