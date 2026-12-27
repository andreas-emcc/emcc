package dev.emcc.plugins.fmv.out;

import dev.emcc.plugins.fmv.out.imagery.ImagerySet;
import dev.emcc.plugins.fmv.out.render.ModelPlace;
import dev.emcc.plugins.fmv.out.terrain.GroundTile;
import dev.emcc.plugins.fmv.out.terrain.TileKey;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.connection.ConnectionRef;
import dev.emcc.sdk.stream.EncodedPicture;
import dev.emcc.sdk.stream.EncoderRef;
import dev.emcc.sdk.stream.EncoderSpec;
import dev.emcc.sdk.worker.Coalescing;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What an output link's compute task takes in its inbox (brief section 10.3 point 9). The inbox
 * coalesces by key: a frame's pose by its camera, so only the newest waits; each encoded picture,
 * ground tile and imagery tile by its own key, so none replaces another of its kind (a ground tile's
 * later answer replaces its earlier one).
 */
public sealed interface TaskItem extends Message, Coalescing {

  /**
   * What the task needs before it renders: the frame, the sender and the link's settings. Sent again
   * after a restart; with a new sender it starts a new transport stream, with the same one (a new bit
   * rate or keyframe interval, owner AJG A) the stream goes on. The encoder follows as {@link UseEncoder}.
   */
  record Setup(EncoderSpec frame, ConnectionRef<SendItem> sender, OutLink link) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "setup";
    }
  }

  /**
   * The link's settings changed only in what a running picture may change (its name, sampling,
   * haze, the degraded camera; {@link OutLink#withLookOf}): used from the next frame, with the same
   * transport stream and encoder (owner, M9.2).
   */
  record Look(OutLink link) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "look";
    }
  }

  /**
   * The link's full status line, the WMS line and the ground's line, which the task shows as its
   * details {@code status}, {@code wms} and {@code ground} in the Monitor (M10: the plugin's status keeps only each link's state, within
   * {@code PluginStatus.MAX_DETAIL}). Only the newest waits.
   */
  record Status(String status, String wms, String ground) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "status";
    }
  }

  /**
   * The encoder the task writes its pictures to from now on (part U: the worker starts it and posts
   * it here, CR-0050 point 1.7), or none while the worker waits to start one again: then the task
   * renders nothing ({@code no encoder}). The transport stream goes on. {@code generation} is the
   * encoder's: the task muxes only its pictures, so that an encoder stopped for a new one (owner AJG
   * A) adds none of its last pictures to the stream.
   */
  record UseEncoder(@Nullable EncoderRef encoder, int generation) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "encoder";
    }
  }

  /**
   * One frame's pose, with what its ST 0601 and ST 0102 need.
   *
   * @param classification ST 0102's classification, 1 to 5
   * @param platformName tag 10: the pose's platform name, else the link's name
   * @param overlay whether the pose asks for the data overlay (CR-0055, function 27)
   * @param rank the camera's classification's place in its policy's order, lowest 0 (function 42)
   * @param models the tracks the worker kept, to draw as models (CR-0059 part 3; functions 40 and 41)
   * @param softness the pose's model softness, 0 to 3 (owner AKT A)
   */
  record Frame(Pose pose, int classification, String platformName, boolean overlay, int rank, List<ModelPlace> models, int softness)
      implements TaskItem {
    public Frame {
      models = List.copyOf(models);
    }

    /** A frame without models: a pose without {@code objects}. */
    public Frame(Pose pose, int classification, String platformName, boolean overlay) {
      this(pose, classification, platformName, overlay, 0, List.of(), 0);
    }

    @Override
    public Object coalesceKey() {
      return "pose:" + pose.camera();
    }
  }

  /**
   * One tile of {@code terrain.heights}' answer (brief section 14, function 51), to parse: {@link
   * GroundTile#BYTES} bytes of posts. It replaces a tile of the same key (an incomplete answer by a
   * later one).
   */
  record Ground(TileKey key, Bytes posts) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "ground:" + key.name();
    }
  }

  /** A tile dropped from the task's ground: beyond the tiles held, or the service went down. */
  record DropGround(TileKey key) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "ground:" + key.name();
    }
  }

  /** The imagery set the link uses from now on (B3), its tiles following; {@code null}: none, the folders are read again (F1). */
  record UseSet(@Nullable ImagerySet set) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "set";
    }
  }

  /** One tile's file of the set in use, to decode. */
  record Tile(String set, ImagerySet.TileSpec spec, Bytes data) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "tile:" + set + "/" + spec.file();
    }
  }

  /**
   * A window of one of the set's GeoTIFFs (M10 F8): 8-bit samples, pixel-interleaved, of 1, 3 or 4
   * bands, placed by {@code spec} (from the window's own georeference); a tile to the task. Its
   * key is its spec's file, which names the window, so a newer window of the same file is another item.
   */
  record Raster(String set, ImagerySet.TileSpec spec, int width, int height, int bands, Bytes samples) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "tile:" + set + "/" + spec.file();
    }
  }

  /** A tile the camera has left: dropped from the task's imagery. */
  record DropTile(String set, ImagerySet.TileSpec spec) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "tile:" + set + "/" + spec.file();
    }
  }

  /** The link's WMS tiles from now on, in this CRS: any WMS tiles the task holds are dropped (F2). */
  record UseWms(ImagerySet.Crs crs) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "wms";
    }
  }

  /** One WMS tile's image, to decode; it replaces a tile of the same key (section 10.5 point 17). */
  record WmsTile(String key, ImagerySet.TileSpec spec, Bytes data) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "wms:" + key;
    }
  }

  /** A WMS tile the view has left: dropped from the task's WMS imagery. */
  record DropWmsTile(String key, ImagerySet.TileSpec spec) implements TaskItem {
    @Override
    public Object coalesceKey() {
      return "wms:" + key;
    }
  }

  /**
   * One encoded picture back from the link's encoder ({@link EncodedPicture}, CR-0050 point 1.5): an
   * H.264 access unit, Annex B, with its picture's time and whether it is a keyframe. Keyed by the
   * encoder's generation and the picture's sequence, so that none ever replaces another, not even
   * one of an encoder started after it (each counts from 0).
   */
  record Encoded(int generation, long sequence, Instant time, boolean keyframe, Bytes accessUnit) implements TaskItem {
    /** The item for a picture of the encoder of this generation. */
    static Encoded of(int generation, EncodedPicture p) {
      return new Encoded(generation, p.sequence(), p.time(), p.keyframe(), p.accessUnit());
    }

    @Override
    public Object coalesceKey() {
      return "encoded:" + generation + ":" + sequence;
    }
  }
}
