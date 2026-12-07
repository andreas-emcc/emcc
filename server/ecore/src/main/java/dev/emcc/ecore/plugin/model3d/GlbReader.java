package dev.emcc.ecore.plugin.model3d;

import dev.emcc.sdk.model3d.Mesh;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ECore's reader of binary glTF 2.0 (GLB) files, its own code (ADR-0067 point 1, CR-0059 part 1):
 * flat-coloured, low-poly models as ECore ships them.
 *
 * <p>It reads the default scene's node tree (TRS or a matrix), every mesh's triangle primitives
 * (positions and indices), and a colour per triangle: the material's base colour factor × the mean
 * of the corners' {@code COLOR_0} × the base colour texture at the triangle's UV centroid, in linear
 * RGB, as spike S12's reader takes it. Skins and animations are ignored, so a skinned mesh is read
 * at its node's transform (its rest pose). Points and lines are skipped. Where a node's transform
 * mirrors (a negative determinant), each triangle's corners are swapped, so they stay
 * counter-clockwise seen from outside, as glTF says.
 *
 * <p>It refuses a file that breaks its limits, whatever made it: the size, the JSON's size and
 * nesting, the counts, every offset and index against what it points into, finite numbers,
 * {@link Mesh#MAX_TRIANGLES}, no external file (every buffer and image is in the GLB itself) and no
 * required extension.
 */
public final class GlbReader {

  /** The largest file: 4 MiB (the shipped ones are up to about 0.9 MB). */
  public static final int MAX_FILE_BYTES = 4 << 20;
  /** The largest JSON chunk: 1 MiB. */
  public static final int MAX_JSON_BYTES = 1 << 20;
  /** The JSON's deepest nesting. */
  public static final int MAX_JSON_NESTING = 64;
  /** The most nodes, meshes, accessors, buffer views, materials, textures and the like, each. */
  public static final int MAX_ITEMS = 4_096;
  /** The deepest node tree. */
  public static final int MAX_NODE_DEPTH = 32;
  /** The most images. */
  public static final int MAX_IMAGES = 16;
  /** An image's longest side, pixels. */
  public static final int MAX_IMAGE_SIDE = 4_096;
  /** The most pixels of all the images a file's materials use, together: 4 Mi. */
  public static final int MAX_IMAGE_PIXELS = 4 << 20;
  /** The most elements an accessor has: as many corners as {@link Mesh#MAX_TRIANGLES} triangles. */
  public static final int MAX_ACCESSOR_COUNT = Mesh.MAX_TRIANGLES * 3;
  /** The most primitives read in a file, over every node that uses a mesh. */
  public static final int MAX_PRIMITIVES = 1_024;
  /** The most accessor elements read in a file, over every primitive. */
  public static final int MAX_ELEMENTS_READ = 1 << 20;

  private static final int MAGIC = 0x46546C67; // "glTF"
  private static final int JSON_CHUNK = 0x4E4F534A; // "JSON"
  private static final int BIN_CHUNK = 0x004E4942; // "BIN\0"
  private static final int FLOAT = 5126;
  private static final int UNSIGNED_BYTE = 5121;
  private static final int UNSIGNED_SHORT = 5123;
  private static final int UNSIGNED_INT = 5125;
  private static final int TRIANGLES = 4;

  private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
      .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(MAX_JSON_NESTING).maxStringLength(MAX_JSON_BYTES).build())
      .build()).build();

  /** Why a file is not read. */
  public static final class Refused extends Exception {
    private static final long serialVersionUID = 1L;

    Refused(String message) {
      super(message);
    }

    Refused(String message, Throwable cause) {
      super(message, cause);
    }
  }

  /**
   * The triangles in glTF's own axes, after the node transforms: 9 floats a triangle (its three
   * corners' x, y and z) and 3 a triangle (its linear RGB colour, 0 to 1).
   */
  public record Triangles(float[] positions, float[] colours) {

    /** The number of triangles. */
    public int count() {
      return positions.length / 9;
    }
  }

  private final JsonNode json;
  private final ByteBuffer bin;
  private final int bufferLength;
  private final java.util.Map<Integer, BufferedImage> images = new java.util.HashMap<>();
  private long pixels;
  private int primitives;
  private long elementsRead;
  private final Set<Integer> reached = new HashSet<>();
  private final FloatList positions = new FloatList();
  private final FloatList colours = new FloatList();

  private GlbReader(JsonNode json, ByteBuffer bin, int bufferLength) {
    this.json = json;
    this.bin = bin;
    this.bufferLength = bufferLength;
  }

  /** Reads a GLB file's triangles, or says why not. */
  public static Triangles read(byte[] file) throws Refused {
    try {
      return parse(file).triangles();
    } catch (RuntimeException e) {
      throw new Refused("a malformed item: " + e, e);
    }
  }

  /** The file's JSON chunk, checked as {@link #read} checks it (the converter's). */
  static JsonNode json(byte[] file) throws Refused {
    return parse(file).json;
  }

  private static GlbReader parse(byte[] file) throws Refused {
    if (file.length > MAX_FILE_BYTES) {
      throw new Refused("the file is over " + MAX_FILE_BYTES + " bytes: " + file.length);
    }
    if (file.length < 20) {
      throw new Refused("not a GLB file: " + file.length + " bytes");
    }
    ByteBuffer b = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
    if (b.getInt(0) != MAGIC) {
      throw new Refused("not a GLB file");
    }
    if (b.getInt(4) != 2) {
      throw new Refused("not GLB version 2: " + b.getInt(4));
    }
    if (Integer.toUnsignedLong(b.getInt(8)) != file.length) {
      throw new Refused("the header's length " + Integer.toUnsignedLong(b.getInt(8)) + " is not the file's " + file.length);
    }
    long jsonLength = Integer.toUnsignedLong(b.getInt(12));
    if (b.getInt(16) != JSON_CHUNK) {
      throw new Refused("the first chunk is not JSON");
    }
    if (jsonLength > MAX_JSON_BYTES || 20 + jsonLength > file.length) {
      throw new Refused("the JSON chunk's length is out of range: " + jsonLength);
    }
    int binAt = 20 + (int) jsonLength;
    ByteBuffer bin = ByteBuffer.allocate(0);
    if (binAt < file.length) {
      if (binAt + 8 > file.length) {
        throw new Refused("a chunk header is cut off");
      }
      long binLength = Integer.toUnsignedLong(b.getInt(binAt));
      if (b.getInt(binAt + 4) != BIN_CHUNK) {
        throw new Refused("the second chunk is not BIN");
      }
      if (binAt + 8 + binLength > file.length) {
        throw new Refused("the BIN chunk's length is out of range: " + binLength);
      }
      bin = ByteBuffer.wrap(file, binAt + 8, (int) binLength).slice().order(ByteOrder.LITTLE_ENDIAN);
    }
    JsonNode json;
    try {
      json = JSON.readTree(file, 20, (int) jsonLength);
    } catch (JacksonException e) {
      throw new Refused("the JSON chunk is not valid JSON: " + e.getOriginalMessage(), e);
    }
    if (json == null || !json.isObject()) {
      throw new Refused("the JSON chunk is not an object");
    }
    JsonNode version = json.path("asset").path("version");
    if (!version.isString() || !version.stringValue().startsWith("2.")) {
      throw new Refused("not glTF 2: asset.version " + version);
    }
    if (json.has("extensionsRequired") && json.get("extensionsRequired").size() > 0) {
      throw new Refused("it requires extensions: " + json.get("extensionsRequired"));
    }
    for (String list : List.of("nodes", "meshes", "accessors", "bufferViews", "materials", "textures", "scenes", "images", "buffers")) {
      if (json.has(list) && !json.get(list).isArray()) {
        throw new Refused(list + " is not an array");
      }
    }
    int bufferLength = 0;
    JsonNode buffers = json.path("buffers");
    if (buffers.size() > 1) {
      throw new Refused("more than the GLB's own buffer: " + buffers.size());
    }
    if (buffers.size() == 1) {
      JsonNode buffer = buffers.get(0);
      if (buffer.has("uri")) {
        throw new Refused("a buffer in another file");
      }
      bufferLength = count(buffer, "byteLength", 0, bin.capacity());
    }
    GlbReader reader = new GlbReader(json, bin, bufferLength);
    for (String list : List.of("nodes", "meshes", "accessors", "bufferViews", "materials", "textures", "scenes")) {
      if (json.path(list).size() > MAX_ITEMS) {
        throw new Refused("more than " + MAX_ITEMS + " " + list);
      }
    }
    return reader;
  }

  private Triangles triangles() throws Refused {
    if (json.path("images").size() > MAX_IMAGES) {
      throw new Refused("more than " + MAX_IMAGES + " images");
    }
    JsonNode scenes = json.path("scenes");
    if (scenes.size() == 0) {
      throw new Refused("no scene");
    }
    int scene = json.has("scene") ? count(json, "scene", 0, scenes.size() - 1) : 0;
    for (JsonNode root : array(scenes.get(scene), "nodes")) {
      node(index(root, json.path("nodes").size()), identity(), 1);
    }
    if (positions.size() == 0) {
      throw new Refused("no triangles");
    }
    return new Triangles(positions.toArray(), colours.toArray());
  }

  /** The image a material uses, decoded at its first use. */
  private BufferedImage image(int index) throws Refused {
    BufferedImage known = images.get(index);
    if (known != null) {
      return known;
    }
    JsonNode image = json.path("images").get(index);
    if (image.has("uri") || !image.has("bufferView")) {
      throw new Refused("an image in another file");
    }
    String type = image.path("mimeType").asString("");
    if (!type.equals("image/png") && !type.equals("image/jpeg")) {
      throw new Refused("an image that is not PNG or JPEG: " + type);
    }
    ByteBuffer view = view(index(image.get("bufferView"), json.path("bufferViews").size()));
    byte[] data = new byte[view.remaining()];
    view.get(data);
    BufferedImage decoded = decode(data, type.substring("image/".length()), MAX_IMAGE_PIXELS - pixels);
    pixels += (long) decoded.getWidth() * decoded.getHeight();
    images.put(index, decoded);
    return decoded;
  }

  /** Decodes an image after checking its size, without decoding a too large one. */
  private static BufferedImage decode(byte[] data, String format, long pixelsLeft) throws Refused {
    // In memory: no cache file and no global ImageIO flag, as ChannelImageInputStream and GeoTiffReader do.
    try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
      Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
      if (!readers.hasNext()) {
        throw new Refused("an image that cannot be read");
      }
      ImageReader reader = readers.next();
      try {
        String actual = reader.getFormatName().toLowerCase(java.util.Locale.ROOT);
        if (!(format.equals("png") ? actual.equals("png") : actual.equals("jpeg") || actual.equals("jpg"))) {
          throw new Refused("an image whose data is not " + format + ": " + actual);
        }
        reader.setInput(in, true, true);
        int width = reader.getWidth(0);
        int height = reader.getHeight(0);
        if (width < 1 || height < 1 || width > MAX_IMAGE_SIDE || height > MAX_IMAGE_SIDE) {
          throw new Refused("an image of " + width + " × " + height + " pixels, over " + MAX_IMAGE_SIDE);
        }
        if ((long) width * height > pixelsLeft) {
          throw new Refused("the images are over " + MAX_IMAGE_PIXELS + " pixels together");
        }
        return reader.read(0);
      } finally {
        reader.dispose();
      }
    } catch (IOException | RuntimeException e) {
      throw new Refused("an image that cannot be read: " + e, e);
    }
  }

  private void node(int index, double[] parent, int depth) throws Refused {
    if (depth > MAX_NODE_DEPTH) {
      throw new Refused("the node tree is deeper than " + MAX_NODE_DEPTH);
    }
    if (!reached.add(index)) {
      throw new Refused("node " + index + " is reached twice");
    }
    JsonNode n = json.path("nodes").get(index);
    double[] m = multiply(parent, local(n));
    if (n.has("mesh")) {
      mesh(json.path("meshes").get(index(n.get("mesh"), json.path("meshes").size())), m);
    }
    for (JsonNode child : array(n, "children")) {
      node(index(child, json.path("nodes").size()), m, depth + 1);
    }
  }

  private void mesh(JsonNode mesh, double[] m) throws Refused {
    boolean mirrored = determinant(m) < 0;
    for (JsonNode p : array(mesh, "primitives")) {
      if (++primitives > MAX_PRIMITIVES) {
        throw new Refused("more than " + MAX_PRIMITIVES + " primitives");
      }
      int mode = p.has("mode") ? count(p, "mode", 0, 6) : TRIANGLES;
      if (mode != TRIANGLES) {
        continue; // points and lines draw nothing here
      }
      JsonNode attributes = p.path("attributes");
      if (!attributes.has("POSITION")) {
        throw new Refused("a primitive without positions");
      }
      Accessor position = accessor(attributes.get("POSITION"));
      if (position.components != 3 || position.type != FLOAT) {
        throw new Refused("positions that are not three floats");
      }
      float[] pos = floats(position);
      int vertices = position.count;
      float @Nullable [] colour = null;
      int colourComponents = 0;
      if (attributes.has("COLOR_0")) {
        Accessor c = accessor(attributes.get("COLOR_0"));
        if ((c.components != 3 && c.components != 4) || c.count != vertices) {
          throw new Refused("vertex colours that do not fit the positions");
        }
        colour = floats(c);
        colourComponents = c.components;
      }
      float @Nullable [] uv = null;
      if (attributes.has("TEXCOORD_0")) {
        Accessor t = accessor(attributes.get("TEXCOORD_0"));
        if (t.components != 2 || t.count != vertices) {
          throw new Refused("texture coordinates that do not fit the positions");
        }
        uv = floats(t);
      }
      int[] indices = p.has("indices") ? indices(accessor(p.get("indices")), vertices) : null;
      int corners = indices != null ? indices.length : vertices;
      if (corners % 3 != 0) {
        throw new Refused("a triangle list of " + corners + " corners");
      }
      if (positions.size() / 9 + corners / 3 > Mesh.MAX_TRIANGLES) {
        throw new Refused("more than " + Mesh.MAX_TRIANGLES + " triangles");
      }
      double[] base = {1, 1, 1};
      @Nullable BufferedImage texture = null;
      if (p.has("material")) {
        JsonNode material = json.path("materials").get(index(p.get("material"), json.path("materials").size()));
        JsonNode pbr = material.path("pbrMetallicRoughness");
        if (pbr.has("baseColorFactor")) {
          JsonNode f = pbr.get("baseColorFactor");
          if (f.size() != 4) {
            throw new Refused("a base colour that is not four numbers");
          }
          base = new double[] {unit(f.get(0)), unit(f.get(1)), unit(f.get(2))};
        }
        JsonNode baseTexture = pbr.path("baseColorTexture");
        if (baseTexture.isObject() && count(baseTexture, "texCoord", 0, 0, 0) == 0) {
          JsonNode tex = json.path("textures").get(index(baseTexture.get("index"), json.path("textures").size()));
          if (tex.has("source")) {
            texture = image(index(tex.get("source"), json.path("images").size()));
          }
        }
      }
      for (int k = 0; k < corners; k += 3) {
        double r = base[0];
        double g = base[1];
        double b = base[2];
        double cr = 0;
        double cg = 0;
        double cb = 0;
        double u = 0;
        double w = 0;
        int[] order = mirrored ? new int[] {0, 2, 1} : new int[] {0, 1, 2};
        for (int j : order) {
          int v = indices != null ? indices[k + j] : k + j;
          double x = pos[v * 3];
          double y = pos[v * 3 + 1];
          double z = pos[v * 3 + 2];
          positions.add(finite(m[0] * x + m[4] * y + m[8] * z + m[12]));
          positions.add(finite(m[1] * x + m[5] * y + m[9] * z + m[13]));
          positions.add(finite(m[2] * x + m[6] * y + m[10] * z + m[14]));
          if (colour != null) {
            cr += colour[v * colourComponents] / 3.0;
            cg += colour[v * colourComponents + 1] / 3.0;
            cb += colour[v * colourComponents + 2] / 3.0;
          }
          if (uv != null) {
            u += uv[v * 2] / 3.0;
            w += uv[v * 2 + 1] / 3.0;
          }
        }
        if (colour != null) {
          r *= cr;
          g *= cg;
          b *= cb;
        }
        if (texture != null && uv != null) {
          int px = Math.floorMod((long) Math.floor(u * texture.getWidth()), texture.getWidth());
          int py = Math.floorMod((long) Math.floor(w * texture.getHeight()), texture.getHeight());
          int argb = texture.getRGB(px, py);
          r *= linear(((argb >> 16) & 0xFF) / 255.0);
          g *= linear(((argb >> 8) & 0xFF) / 255.0);
          b *= linear((argb & 0xFF) / 255.0);
        }
        colours.add(clamp(r));
        colours.add(clamp(g));
        colours.add(clamp(b));
      }
    }
  }

  /** sRGB to linear. */
  static double linear(double s) {
    return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
  }

  private record Accessor(int view, int offset, int count, int components, int type, int stride) {}

  private Accessor accessor(JsonNode ref) throws Refused {
    JsonNode a = json.path("accessors").get(index(ref, json.path("accessors").size()));
    if (a.has("sparse")) {
      throw new Refused("a sparse accessor");
    }
    if (!a.has("bufferView")) {
      throw new Refused("an accessor without a buffer view");
    }
    int view = index(a.get("bufferView"), json.path("bufferViews").size());
    int type = count(a, "componentType", 5120, 5126);
    int size = switch (type) {
      case FLOAT, UNSIGNED_INT -> 4;
      case UNSIGNED_SHORT, 5122 -> 2;
      case UNSIGNED_BYTE, 5120 -> 1;
      default -> throw new Refused("component type " + type);
    };
    int components = switch (a.path("type").asString("")) {
      case "SCALAR" -> 1;
      case "VEC2" -> 2;
      case "VEC3" -> 3;
      case "VEC4" -> 4;
      default -> throw new Refused("accessor type " + a.path("type"));
    };
    int count = count(a, "count", 1, MAX_ACCESSOR_COUNT);
    int offset = count(a, "byteOffset", 0, Integer.MAX_VALUE, 0);
    JsonNode v = json.path("bufferViews").get(view);
    int element = components * size;
    int stride = v.has("byteStride") ? count(v, "byteStride", element, 252) : element;
    long end = (long) offset + (long) stride * (count - 1) + element;
    if (end > viewLength(view)) {
      throw new Refused("an accessor beyond its buffer view");
    }
    return new Accessor(view, offset, count, components, type, stride);
  }

  /** An accessor's values as floats; normalised unsigned integers scaled to 0 to 1. */
  private float[] floats(Accessor a) throws Refused {
    reading(a);
    ByteBuffer b = view(a.view);
    float[] out = new float[a.count * a.components];
    int size = a.type == FLOAT ? 4 : a.type == UNSIGNED_SHORT ? 2 : 1;
    for (int i = 0; i < a.count; i++) {
      for (int c = 0; c < a.components; c++) {
        int at = a.offset + i * a.stride + c * size;
        float value = switch (a.type) {
          case FLOAT -> b.getFloat(at);
          case UNSIGNED_SHORT -> (b.getShort(at) & 0xFFFF) / 65535f;
          case UNSIGNED_BYTE -> (b.get(at) & 0xFF) / 255f;
          default -> throw new Refused("component type " + a.type + " for floats");
        };
        if (!Float.isFinite(value)) {
          throw new Refused("a number that is not finite");
        }
        out[i * a.components + c] = value;
      }
    }
    return out;
  }

  private int[] indices(Accessor a, int vertices) throws Refused {
    if (a.components != 1) {
      throw new Refused("indices that are not scalars");
    }
    reading(a);
    ByteBuffer b = view(a.view);
    int[] out = new int[a.count];
    for (int i = 0; i < a.count; i++) {
      int at = a.offset + i * a.stride;
      long index = switch (a.type) {
        case UNSIGNED_INT -> Integer.toUnsignedLong(b.getInt(at));
        case UNSIGNED_SHORT -> b.getShort(at) & 0xFFFF;
        case UNSIGNED_BYTE -> b.get(at) & 0xFF;
        default -> throw new Refused("index type " + a.type);
      };
      if (index >= vertices) {
        throw new Refused("index " + index + " beyond the " + vertices + " vertices");
      }
      out[i] = (int) index;
    }
    return out;
  }

  /** Counts what the file makes the reader read, so that it cannot make it read one large accessor many times. */
  private void reading(Accessor a) throws Refused {
    elementsRead += (long) a.count * a.components;
    if (elementsRead > MAX_ELEMENTS_READ) {
      throw new Refused("more than " + MAX_ELEMENTS_READ + " accessor elements to read");
    }
  }

  /** A member that must be an array, as a list; none when it is absent. */
  private static List<JsonNode> array(JsonNode o, String name) throws Refused {
    JsonNode v = o.get(name);
    if (v == null) {
      return List.of();
    }
    if (!v.isArray()) {
      throw new Refused(name + " is not an array");
    }
    List<JsonNode> out = new ArrayList<>();
    v.values().forEach(out::add);
    return out;
  }

  private ByteBuffer view(int index) throws Refused {
    JsonNode v = json.path("bufferViews").get(index);
    if (count(v, "buffer", 0, 0) != 0) {
      throw new Refused("a buffer view of another buffer");
    }
    int offset = count(v, "byteOffset", 0, Integer.MAX_VALUE, 0);
    int length = viewLength(index);
    if ((long) offset + length > bufferLength) {
      throw new Refused("a buffer view beyond its buffer");
    }
    return bin.slice(offset, length).order(ByteOrder.LITTLE_ENDIAN);
  }

  private int viewLength(int index) throws Refused {
    return count(json.path("bufferViews").get(index), "byteLength", 1, MAX_FILE_BYTES);
  }

  /** A node's local matrix, column-major as glTF's. */
  private static double[] local(JsonNode n) throws Refused {
    if (n.has("matrix")) {
      double[] m = numbers(n.get("matrix"), 16);
      return m;
    }
    double[] t = n.has("translation") ? numbers(n.get("translation"), 3) : new double[] {0, 0, 0};
    double[] q = n.has("rotation") ? numbers(n.get("rotation"), 4) : new double[] {0, 0, 0, 1};
    double[] s = n.has("scale") ? numbers(n.get("scale"), 3) : new double[] {1, 1, 1};
    double x = q[0];
    double y = q[1];
    double z = q[2];
    double w = q[3];
    double[] m = new double[16];
    m[0] = (1 - 2 * (y * y + z * z)) * s[0];
    m[1] = (2 * (x * y + z * w)) * s[0];
    m[2] = (2 * (x * z - y * w)) * s[0];
    m[4] = (2 * (x * y - z * w)) * s[1];
    m[5] = (1 - 2 * (x * x + z * z)) * s[1];
    m[6] = (2 * (y * z + x * w)) * s[1];
    m[8] = (2 * (x * z + y * w)) * s[2];
    m[9] = (2 * (y * z - x * w)) * s[2];
    m[10] = (1 - 2 * (x * x + y * y)) * s[2];
    m[12] = t[0];
    m[13] = t[1];
    m[14] = t[2];
    m[15] = 1;
    return m;
  }

  private static double[] numbers(JsonNode a, int n) throws Refused {
    if (!a.isArray() || a.size() != n) {
      throw new Refused("not " + n + " numbers: " + a);
    }
    double[] v = new double[n];
    for (int i = 0; i < n; i++) {
      JsonNode x = a.get(i);
      if (!x.isNumber() || !Double.isFinite(x.doubleValue())) {
        throw new Refused("not a finite number: " + x);
      }
      v[i] = x.doubleValue();
    }
    return v;
  }

  static double determinant(double[] m) {
    return m[0] * (m[5] * m[10] - m[9] * m[6]) - m[4] * (m[1] * m[10] - m[9] * m[2]) + m[8] * (m[1] * m[6] - m[5] * m[2]);
  }

  private static double[] identity() {
    double[] m = new double[16];
    m[0] = 1;
    m[5] = 1;
    m[10] = 1;
    m[15] = 1;
    return m;
  }

  private static double[] multiply(double[] a, double[] b) {
    double[] m = new double[16];
    for (int c = 0; c < 4; c++) {
      for (int r = 0; r < 4; r++) {
        m[c * 4 + r] = a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1] + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3];
      }
    }
    return m;
  }

  private static int index(@Nullable JsonNode ref, int size) throws Refused {
    if (ref == null || !ref.isIntegralNumber() || !ref.canConvertToInt() || ref.intValue() < 0 || ref.intValue() >= size) {
      throw new Refused("an index out of range: " + ref + " of " + size);
    }
    return ref.intValue();
  }

  private static int count(JsonNode o, String name, int min, int max) throws Refused {
    JsonNode v = o.get(name);
    if (v == null || !v.isIntegralNumber() || !v.canConvertToInt() || v.intValue() < min || v.intValue() > max) {
      throw new Refused(name + " is not a whole number from " + min + " to " + max + ": " + v);
    }
    return v.intValue();
  }

  private static int count(JsonNode o, String name, int min, int max, int absent) throws Refused {
    return o.has(name) ? count(o, name, min, max) : absent;
  }

  private static double unit(JsonNode v) throws Refused {
    if (!v.isNumber() || !Double.isFinite(v.doubleValue())) {
      throw new Refused("not a finite number: " + v);
    }
    return clamp(v.doubleValue());
  }

  private static float finite(double v) throws Refused {
    float f = (float) v;
    if (!Float.isFinite(f)) {
      throw new Refused("a position that is not finite");
    }
    return f;
  }

  private static float clamp(double v) {
    return (float) Math.max(0, Math.min(1, v));
  }

  /** A growing float array. */
  private static final class FloatList {
    private float[] values = new float[1024];
    private int size;

    void add(float v) {
      if (size == values.length) {
        values = java.util.Arrays.copyOf(values, size * 2);
      }
      values[size++] = v;
    }

    int size() {
      return size;
    }

    float[] toArray() {
      return java.util.Arrays.copyOf(values, size);
    }
  }
}
