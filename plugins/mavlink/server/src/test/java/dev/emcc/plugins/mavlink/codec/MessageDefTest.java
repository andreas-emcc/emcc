package dev.emcc.plugins.mavlink.codec;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Checks every hand-written definition against MAVLink's XML (the test resources, commit
 * {@code 3c74ee39}): the fields, their order, types, array lengths and extension marks, and
 * {@code CRC_EXTRA} computed here on its own from the XML.
 */
class MessageDefTest {

  record XmlField(String type, String name, boolean extension) {}

  private static final Map<Integer, String> NAMES = new HashMap<>();
  private static final Map<Integer, List<XmlField>> XML = readXml();

  @Test
  void everyDefinitionMatchesTheXml() {
    for (MessageDef def : Messages.ALL) {
      List<XmlField> xml = XML.get(def.id());
      assertThat(xml).as("%s in the XML", def).isNotNull();
      assertThat(NAMES.get(def.id())).isEqualTo(def.name());
      List<XmlField> ours = def.fields().stream()
          .map(f -> new XmlField(f.type().xmlName() + (f.isArray() ? "[" + f.length() + "]" : ""), f.name(), f.extension())).toList();
      List<XmlField> theirs = xml.stream().map(f -> new XmlField(f.type().replace("uint8_t_mavlink_version", "uint8_t"), f.name(), f.extension())).toList();
      assertThat(ours).as("%s fields", def).isEqualTo(theirs);
      assertThat(def.crcExtra()).as("%s CRC_EXTRA", def).isEqualTo(crcExtraFromXml(def.name(), xml));
    }
  }

  @Test
  void crcExtrasAreTheKnownOnes() {
    // As MAVLink's published C headers have them, for a check independent of both computations.
    assertThat(Messages.HEARTBEAT.crcExtra()).isEqualTo(50);
    assertThat(Messages.SYS_STATUS.crcExtra()).isEqualTo(124);
    assertThat(Messages.GPS_RAW_INT.crcExtra()).isEqualTo(24);
    assertThat(Messages.ATTITUDE.crcExtra()).isEqualTo(39);
    assertThat(Messages.GLOBAL_POSITION_INT.crcExtra()).isEqualTo(104);
    assertThat(Messages.VFR_HUD.crcExtra()).isEqualTo(20);
    assertThat(Messages.COMMAND_LONG.crcExtra()).isEqualTo(152);
    assertThat(Messages.COMMAND_ACK.crcExtra()).isEqualTo(143);
    assertThat(Messages.PARAM_VALUE.crcExtra()).isEqualTo(220);
    assertThat(Messages.MISSION_ITEM_INT.crcExtra()).isEqualTo(38);
  }

  @Test
  void wireOrderSortsBaseFieldsBySizeAndKeepsExtensionsLast() {
    assertThat(Messages.HEARTBEAT.wireOrder().stream().map(Field::name))
        .containsExactly("custom_mode", "type", "autopilot", "base_mode", "system_status", "mavlink_version");
    assertThat(Messages.HEARTBEAT.baseLength()).isEqualTo(9);
    assertThat(Messages.GLOBAL_POSITION_INT.baseLength()).isEqualTo(28);
    assertThat(Messages.COMMAND_ACK.baseLength()).isEqualTo(3);
    assertThat(Messages.COMMAND_ACK.maxLength()).isEqualTo(10);
  }

  private static int crcExtraFromXml(String name, List<XmlField> fields) {
    List<XmlField> base = new ArrayList<>(fields.stream().filter(f -> !f.extension()).toList());
    base.sort((a, b) -> Integer.compare(size(b.type()), size(a.type())));
    var crc = new Crc();
    crc.accumulate((name + " ").getBytes(StandardCharsets.US_ASCII));
    for (XmlField f : base) {
      String type = f.type();
      int bracket = type.indexOf('[');
      String baseType = (bracket < 0 ? type : type.substring(0, bracket)).replace("uint8_t_mavlink_version", "uint8_t");
      crc.accumulate((baseType + " ").getBytes(StandardCharsets.US_ASCII));
      crc.accumulate((f.name() + " ").getBytes(StandardCharsets.US_ASCII));
      if (bracket >= 0) {
        crc.accumulate(Integer.parseInt(type.substring(bracket + 1, type.length() - 1)));
      }
    }
    return (crc.value() & 0xFF) ^ (crc.value() >>> 8);
  }

  private static int size(String type) {
    String t = type.contains("[") ? type.substring(0, type.indexOf('[')) : type;
    return switch (t) {
      case "uint64_t", "int64_t", "double" -> 8;
      case "uint32_t", "int32_t", "float" -> 4;
      case "uint16_t", "int16_t" -> 2;
      default -> 1;
    };
  }

  private static Map<Integer, List<XmlField>> readXml() {
    Map<Integer, List<XmlField>> out = new HashMap<>();
    for (String file : List.of("minimal.xml", "standard.xml", "common.xml")) {
      try (InputStream in = MessageDefTest.class.getResourceAsStream("/mavlink-definitions/" + file)) {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setExpandEntityReferences(false);
        NodeList messages = factory.newDocumentBuilder().parse(in).getElementsByTagName("message");
        for (int i = 0; i < messages.getLength(); i++) {
          Element m = (Element) messages.item(i);
          int id = Integer.parseInt(m.getAttribute("id"));
          List<XmlField> fields = new ArrayList<>();
          boolean ext = false;
          for (Node n = m.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e) {
              if (e.getTagName().equals("extensions")) {
                ext = true;
              } else if (e.getTagName().equals("field")) {
                fields.add(new XmlField(e.getAttribute("type"), e.getAttribute("name"), ext));
              }
            }
          }
          out.put(id, fields);
          NAMES.put(id, m.getAttribute("name"));
        }
      } catch (Exception e) {
        throw new IllegalStateException("cannot read " + file, e);
      }
    }
    return out;
  }
}
