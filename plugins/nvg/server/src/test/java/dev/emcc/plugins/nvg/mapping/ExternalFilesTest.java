package dev.emcc.plugins.nvg.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.plugins.nvg.Xsd;
import dev.emcc.plugins.nvg.codec.Item;
import dev.emcc.plugins.nvg.codec.Limits;
import dev.emcc.plugins.nvg.codec.NvgDocument;
import dev.emcc.plugins.nvg.codec.NvgReader;
import dev.emcc.plugins.nvg.codec.NvgWriter;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Classifications;
import dev.emcc.sdk.model.Actor;
import dev.emcc.sdk.model.ExternalRef;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Meta;
import dev.emcc.sdk.model.SecurityLabel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * An external system's NVG files (MCA, 2026-12-07; owner APL A). The files stay outside git: the folder
 * is named by {@code EMC2_NVG_DATA} only, and this test is skipped without it. It reads every
 * {@code *.nvg} in the folder and its subfolders and checks that each item maps, that each symbol is
 * understood (none becomes the unknown symbol), and that the export of the result is valid NVG. It prints
 * counts only, never the files' data.
 */
class ExternalFilesTest {

  static final String UNSET = "EMC2_NVG_DATA is not set: it names the folder of an external system's NVG files";

  private static final UUID LAYER = UUID.fromString("00000000-0000-0000-0000-00000000000b");
  private static final ItemMapper.Context CTX =
      new ItemMapper.Context("nvg-file", LAYER, SecurityLabel.of("NATO", "UNCLASSIFIED"), Classifications.nato());
  private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");

  private static List<Path> files() throws IOException {
    String env = System.getenv("EMC2_NVG_DATA");
    Assumptions.assumeTrue(env != null && !env.isBlank(), UNSET);
    Path folder = Path.of(env);
    Assumptions.assumeTrue(Files.isDirectory(folder), "EMC2_NVG_DATA is not a folder");
    try (Stream<Path> walk = Files.walk(folder)) {
      List<Path> files = walk.filter(p -> p.getFileName().toString().endsWith(".nvg")).sorted().toList();
      Assumptions.assumeTrue(!files.isEmpty(), "no .nvg file in EMC2_NVG_DATA");
      return files;
    }
  }

  @Test
  void everyItemMapsWithAKnownSymbolAndGoesOutAsValidNvg() throws IOException {
    List<String> problems = new ArrayList<>();
    for (Path file : files()) {
      NvgDocument doc = NvgReader.read(Bytes.of(Files.readAllBytes(file)), Limits.DEFAULT).document();
      Map<String, Integer> counts = new TreeMap<>();
      List<Item> out = new ArrayList<>();
      int n = 0;
      for (Item item : doc.items()) {
        n++;
        ItemMapper.Mapped m = ItemMapper.map(item, CTX);
        if (m.content() == null) {
          problems.add(file.getFileName() + " item " + n + ": skipped, " + m.skipped());
          continue;
        }
        MapObjectContent c = m.content();
        String symbol = c.symbol() == null ? "no symbol" : c.symbol().standard().name();
        counts.merge(item.kind().element() + " -> " + c.type() + " (" + symbol + ")", 1, Integer::sum);
        var ext = c.extensions().get(ItemMapper.NAMESPACE);
        if (c.symbol() != null && c.symbol().sidc().equals(Symbols.UNKNOWN_SIDC) && ext != null && ext.get("symbol") != null) {
          problems.add(file.getFileName() + " item " + n + ": its symbol was not understood");
        }
        for (String note : m.notes()) {
          problems.add(file.getFileName() + " item " + n + ": " + note);
        }
        var audit = new Meta.Audit(NOW, Actor.plugin("nvg"));
        out.add(ObjectMapper.toItem(new MapObject(UUID.nameUUIDFromBytes(item.uri().getBytes()), 1, c,
            new Meta(audit, audit, new ExternalRef("nvg-file:" + file.getFileName(), item.uri())))));
      }
      System.out.println(file.getFileName() + ": " + doc.items().size() + " items, " + counts);
      Xsd.validate(NvgWriter.write(doc.label(), NOW, List.of(new NvgWriter.Group("urn:g", "G", out))));
    }
    assertThat(problems).isEmpty();
  }
}
