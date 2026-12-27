package dev.emcc.ecore.layers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.json.Problem;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.Position;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** ADR-0074 points 1, 3 and 9 (M12 C4): a layer file read and checked whole, against the data model's examples. */
class LayerFileReaderTest {

  private static final Path EXAMPLES = Path.of("../../model/examples");

  private final LayerFileReader reader = new LayerFileReader(new ModelJson(), 100_000, 64);

  private static String example(String folder, String name) throws IOException {
    return Files.readString(EXAMPLES.resolve(folder).resolve(name));
  }

  @Test
  void theValidExampleIsReadWithEveryNamespaceAndItsMeta() throws IOException {
    LayerFile file = reader.read(example("valid", "layer-file.json"));

    assertThat(file.layerId()).isEqualTo(UUID.fromString("0193b6a0-1c2d-7e3f-8a40-5b6c7d8e9f01"));
    assertThat(file.layer().name()).isEqualTo("Sundsvall patrol");
    assertThat(file.plugins()).extracting(LayerFile.Plugin::id).containsExactly("cot", "draw-symbols");
    assertThat(file.highestClassification()).containsExactly(new LayerFile.Classification("NATO", "RESTRICTED"));
    assertThat(file.objects()).hasSize(2);
    LayerFile.Entry first = file.objects().getFirst();
    assertThat(first.content().extensions().namespaces()).containsOnlyKeys("cot", "draw-symbols");
    assertThat(first.meta().externalRef().id()).isEqualTo("ANDROID-358240051111110");
    // A point where latitude differs from longitude, longitude first (ADR-0007)
    assertThat(first.content().geometry()).isEqualTo(new Geometry.Point(Position.of(17.3069, 62.3908)));
    assertThat(first.annotations()).isZero();
  }

  @Test
  void theEmptyExampleIsRead() throws IOException {
    assertThat(reader.read(example("valid", "layer-file-empty.json")).objects()).isEmpty();
  }

  static Stream<String> invalid() throws IOException {
    return Stream.concat(Files.list(EXAMPLES.resolve("invalid")), Files.list(EXAMPLES.resolve("invalid-by-rule")))
        .map(p -> EXAMPLES.relativize(p).toString().replace('\\', '/')).filter(n -> n.contains("/layer-file-")
            || n.contains("/rule-26-layer-file-")).sorted();
  }

  @ParameterizedTest
  @MethodSource("invalid")
  void everyInvalidExampleIsRefusedWhole(String name) throws IOException {
    String text = Files.readString(EXAMPLES.resolve(name));

    LayerFileReader.Refused refused = catchThrowableOfType(LayerFileReader.Refused.class, () -> reader.read(text));

    assertThat(refused).as(name).isNotNull();
    assertThat(refused.problems()).isNotEmpty();
    if (name.contains("rule-26")) {
      assertThat(refused.problems()).allSatisfy(p -> assertThat(p.problem()).endsWith("(model rule 26)"));
    }
  }

  @Test
  void theInvalidExamplesAreThere() throws IOException {
    assertThat(invalid().toList()).hasSize(5);
  }

  @Test
  void aNewerFormatVersionIsRefusedWithWhy() throws IOException {
    String text = example("invalid", "layer-file-format-version-2.json");

    assertThatThrownBy(() -> reader.read(text)).isInstanceOf(LayerFileReader.Refused.class)
        .hasMessage("the file's format version 2 is newer than this emcc reads (1)");
  }

  @Test
  void anotherFormatIsNoLayerFile() {
    assertThatThrownBy(() -> reader.read("{\"format\":\"emcc-settings\",\"formatVersion\":1}"))
        .hasMessage("not a layer file: its format is not emcc-layer");
    assertThatThrownBy(() -> reader.read("[1,2]")).hasMessage("not a layer file: its format is not emcc-layer");
    assertThatThrownBy(() -> reader.read("{nope")).hasMessage("not a layer file: not JSON, or nested more than 64 deep");
  }

  @Test
  void jsonNestedTooDeepIsRefusedBeforeTheSchema() {
    String deep = "{\"format\":\"emcc-layer\",\"x\":" + "[".repeat(70) + "]".repeat(70) + "}";

    assertThatThrownBy(() -> reader.read(deep)).hasMessage("not a layer file: not JSON, or nested more than 64 deep");
  }

  @Test
  void moreObjectsThanAllowedAreRefusedBeforeTheSchema() throws IOException {
    LayerFileReader small = new LayerFileReader(new ModelJson(), 1, 64);

    assertThatThrownBy(() -> small.read(example("valid", "layer-file.json")))
        .hasMessage("the file has 2 objects; at most 1 are imported");
  }

  @Test
  void aRefusalListsTheFirstHundredProblemsAndSaysThereMayBeMore() throws IOException {
    String one = example("valid", "layer-file.json");
    // 150 objects whose layerId is not the layer's (rule 26): each one a problem
    String object = "{\"id\":\"%s\",\"meta\":{\"created\":{\"at\":\"2026-12-13T08:00:00.000Z\",\"by\":{\"plugin\":\"x\"}},"
        + "\"modified\":{\"at\":\"2026-12-13T08:00:00.000Z\",\"by\":{\"plugin\":\"x\"}}},\"content\":{\"type\":\"core.symbol\","
        + "\"dataType\":\"core.general\",\"dataSource\":\"manual\",\"layerId\":\"" + UUID.randomUUID() + "\","
        + "\"geometry\":{\"type\":\"Point\",\"coordinates\":[17.3,62.4]},\"symbol\":{\"standard\":\"APP-6D\",\"sidc\":\"10031000001211000000\"},\"label\":{\"policyIdentifier\":{\"name\":\"NATO\"},"
        + "\"classification\":\"UNCLASSIFIED\"}}}";
    StringBuilder objects = new StringBuilder();
    for (int i = 0; i < 150; i++) {
      objects.append(i == 0 ? "" : ",").append(object.formatted(UUID.randomUUID()));
    }
    String text = one.substring(0, one.indexOf("\"objects\"")) + "\"objects\": [" + objects + "]}";

    LayerFileReader.Refused refused = catchThrowableOfType(LayerFileReader.Refused.class, () -> reader.read(text));

    assertThat(refused.count()).as(refused.problems().getFirst().toString()).isEqualTo(LayerFileReader.MAX_PROBLEMS); // SEC-062
    assertThat(refused.more()).isTrue();
    assertThat(refused.problems()).hasSize(LayerFileReader.MAX_PROBLEMS).first().extracting(Problem::path)
        .isEqualTo("/objects/0/content/layerId");
  }

  // ---- SEC-062: a check holds at most MAX_PROBLEMS problems, and the lists are refused by their size --------------

  private static final tools.jackson.databind.json.JsonMapper MAPPER = tools.jackson.databind.json.JsonMapper.builder().build();
  private static final String LAYER_ID = "0193b6a0-1c2d-7e3f-8a40-5b6c7d8e9f01";

  /** The valid example with {@code objects} replaced by this JSON array text. */
  private static String withObjects(String objects) throws IOException {
    String one = example("valid", "layer-file.json");
    return one.substring(0, one.indexOf("\"objects\"")) + "\"objects\": " + objects + "}";
  }

  /** The valid example's first object with this geometry. */
  private static String withGeometry(String geometry) throws IOException {
    return example("valid", "layer-file.json").replace("{ \"type\": \"Point\", \"coordinates\": [17.3069, 62.3908] }", geometry);
  }

  private LayerFileReader.Refused refused(String text) {
    LayerFileReader.Refused refused = catchThrowableOfType(LayerFileReader.Refused.class, () -> reader.read(text));
    assertThat(refused).isNotNull();
    return refused;
  }

  @Test
  void aListOtherThanTheObjectsIsRefusedByItsSizeBeforeTheSchema() throws IOException {
    String plugins = "[" + "1,".repeat(3_000_000) + "1]";
    String text = example("valid", "layer-file.json").replaceFirst("\"plugins\": \\[[^\\]]*\\]", "\"plugins\": " + plugins);

    LayerFileReader.Refused refused = refused(text);

    assertThat(refused.count()).isOne();
    assertThat(refused.problems()).singleElement().extracting(Problem::path).isEqualTo("/plugins");
  }

  @Test
  void manyObjectsWithManyProblemsStopTheCheckAtTheLimit() throws IOException {
    String object = "{\"id\": \"x\", \"meta\": {}, \"content\": {}}";
    String text = withObjects("[" + (object + ",").repeat(99_999) + object + "]");

    LayerFileReader.Refused refused = refused(text);

    assertThat(refused.count()).isEqualTo(LayerFileReader.MAX_PROBLEMS);
    assertThat(refused.more()).isTrue();
    assertThat(refused.problems()).first().extracting(Problem::path).asString().startsWith("/objects/0/");
  }

  @Test
  void aGeometryWithMillionsOfBadPositionsStopsTheCheckAtTheLimit() throws IOException {
    String text = withGeometry("{\"type\": \"MultiPoint\", \"coordinates\": [" + "\"a\",".repeat(1_000_000) + "\"a\"]}");

    LayerFileReader.Refused refused = refused(text);

    assertThat(refused.count()).isEqualTo(LayerFileReader.MAX_PROBLEMS);
    assertThat(refused.more()).isTrue();
    assertThat(refused.problems()).first().extracting(Problem::path).isEqualTo("/objects/0/content/geometry/coordinates/0");
  }

  @Test
  void aGeometryOfAnUnknownTypeIsOneProblem() throws IOException {
    LayerFileReader.Refused refused = refused(withGeometry("{\"type\": \"Blob\", \"coordinates\": [17.3, 62.4]}"));

    assertThat(refused.problems()).extracting(Problem::path).contains("/objects/0/content/geometry/type");
    assertThat(refused.problems()).filteredOn(p -> p.path().startsWith("/objects/0/content/geometry")).hasSize(1);
  }

  @Test
  void aBadPositionInItsOwnBranchIsFoundWhereItIs() throws IOException {
    LayerFileReader.Refused refused = refused(withGeometry("{\"type\": \"Point\", \"coordinates\": [17.3, 162.4]}"));

    assertThat(refused.problems()).extracting(Problem::path).containsExactly("/objects/0/content/geometry/coordinates/1");
  }

  // ---- SEC-062: the number of JSON values ------------------------------------------------------------------------

  /** The bytes this thread has allocated so far. */
  private static long allocated() {
    return ((com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean()).getCurrentThreadAllocatedBytes();
  }

  @Test
  void aFileOfMoreValuesThanTheLimitIsRefusedQuicklyWithoutItsTree() throws IOException {
    // The SRA's file: one object whose extension holds a list of 33 million small numbers (66 MB)
    String text = example("valid", "layer-file.json").replaceFirst("\"draw-symbols\": \\{",
        "\"draw-symbols\": {\"zz\": [" + "0,".repeat(33_000_000 - 1) + "0],");

    long start = System.nanoTime();
    long before = allocated();
    LayerFileReader.Refused refused = refused(text);
    long took = (System.nanoTime() - start) / 1_000_000;
    long held = allocated() - before;

    assertThat(refused).hasMessage("the file holds more than 10000000 JSON values; at most 10000000 are read");
    assertThat(refused.problems()).singleElement().extracting(Problem::path).isEqualTo("");
    assertThat(took).as("ms").isLessThan(10_000);
    assertThat(held).as("bytes allocated; the tree alone would be over 600 MB").isLessThan(32L * 1024 * 1024);
  }

  @Test
  void theValueLimitCountsNamesAndBracketsAndIsKeptExactly() throws IOException {
    String one = example("valid", "layer-file.json");
    long counted = 0;
    try (var parser = MAPPER.createParser(one)) {
      while (parser.nextToken() != null) {
        counted++;
      }
    }
    long values = counted;

    assertThat(new LayerFileReader(new ModelJson(), 100_000, 64, values).read(one).objects()).hasSize(2);
    assertThatThrownBy(() -> new LayerFileReader(new ModelJson(), 100_000, 64, values - 1).read(one))
        .hasMessage("the file holds more than " + (values - 1) + " JSON values; at most " + (values - 1) + " are read");
  }

  @Test
  void aHundredThousandOrdinaryObjectsAreStillRead() throws IOException {
    String one = example("valid", "layer-file.json");
    var second = MAPPER.readTree(one).get("objects").get(1);
    String object = second.toString();
    String id = second.get("id").stringValue();
    StringBuilder objects = new StringBuilder("[");
    for (int i = 0; i < 100_000; i++) {
      objects.append(i == 0 ? "" : ",").append(object.replace(id, UUID.randomUUID().toString()));
    }
    String text = withObjects(objects.append("]").toString());
    assertThat(text.length()).as("about the SRA's 62 MB, under max-size").isBetween(60_000_000, 64 * 1024 * 1024);

    assertThat(reader.read(text).objects()).hasSize(100_000);
  }

  @Test
  void theValueLimitFollowsTheHeap() {
    LayerFileLimits limits = LayerFileLimits.DEFAULT; // 10 million values, two imports at once
    long gib = 1024L * 1024 * 1024;

    assertThat(limits.valuesOnHeap(8 * gib)).isEqualTo(10_000_000);
    assertThat(limits.valuesOnHeap(2 * gib)).as("half of 2 GiB for two imports, 64 B a value").isEqualTo(8_388_608);
    assertThat(limits.valuesOnHeap(1024)).isEqualTo(1000);
    assertThatThrownBy(() -> new LayerFileLimits(1024, 1, 64, 999, 1, 2)).hasMessage("max-values must be at least 1000: 999");
  }

  static Stream<String> objectExamples() throws IOException {
    return Stream.concat(Files.list(EXAMPLES.resolve("valid")), Files.list(EXAMPLES.resolve("invalid")))
        .filter(p -> p.getFileName().toString().startsWith("object-"))
        .map(p -> EXAMPLES.relativize(p).toString().replace('\\', '/')).sorted();
  }

  /** The object checks one at a time, its geometry in its own branch, give the whole schema's verdict. */
  @ParameterizedTest
  @MethodSource("objectExamples")
  void everyObjectExampleGetsTheWholeSchemasVerdict(String name) throws IOException {
    var example = (tools.jackson.databind.node.ObjectNode) MAPPER.readTree(Files.readString(EXAMPLES.resolve(name)));
    var file = (tools.jackson.databind.node.ObjectNode) MAPPER.readTree(example("valid", "layer-file.json"));
    var entry = MAPPER.createObjectNode();
    entry.set("id", example.get("id"));
    entry.set("meta", file.get("objects").get(0).get("meta"));
    var content = example.deepCopy();
    content.remove(java.util.List.of("id", "version", "meta"));
    content.put("layerId", LAYER_ID);
    entry.set("content", content);
    file.set("objects", MAPPER.createArrayNode().add(entry));
    String text = file.toString();

    boolean whole = new ModelJson().validate(dev.emcc.ecore.json.ModelSchemas.Document.LAYER_FILE, MAPPER.readTree(text)).isEmpty();
    LayerFileReader.Refused refused = catchThrowableOfType(LayerFileReader.Refused.class, () -> reader.read(text));

    assertThat(refused == null).as(name + (refused == null ? "" : ": " + refused.problems())).isEqualTo(whole);
    assertThat(whole).as(name).isEqualTo(name.startsWith("valid/"));
  }
}
