package dev.emcc.plugins.mavlink.link;

import dev.emcc.plugins.mavlink.codec.Drop;
import dev.emcc.plugins.mavlink.codec.Frame;
import dev.emcc.plugins.mavlink.codec.FrameParser;
import dev.emcc.sdk.connection.ConnectionRef;
import dev.emcc.sdk.connection.TaskContext;
import dev.emcc.sdk.worker.SendResult;
import dev.emcc.sdk.worker.WorkerRef;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What a socket's reader does with the bytes it received: cuts frames, checks their signatures on a
 * link with a key (the brief, function 21), counts what it drops, and sends each message to the
 * link's worker as an immutable message. It never touches the worker's state and holds no socket.
 */
final class Receiver implements FrameParser.Sink {

  /** A timestamp more than a minute older than the link's newest is old (function 21): 10 µs units. */
  static final long LATEST_WINDOW = 60L * 100_000;

  private final FrameParser parser = new FrameParser();
  private final UUID session;
  private final WorkerRef<LinkMsg> worker;
  private final TaskContext<?> task;
  /** The link's own task: its counters are the link's (the brief, function 29). */
  private final ConnectionRef<?> link;
  /** The link's key's name, or null: no checks. */
  private final @Nullable String key;
  /** The newest timestamp of each stream: system, component and link id. */
  private final Map<Integer, Long> streams = new HashMap<>();
  private long newest = -1;
  /** Whether the log already says that the key has gone (a key removed while the link runs). */
  private boolean keyGoneLogged;

  Receiver(UUID session, WorkerRef<LinkMsg> worker, TaskContext<?> task, ConnectionRef<?> link, @Nullable String key) {
    this.session = session;
    this.worker = worker;
    this.task = task;
    this.link = link;
    this.key = key;
  }

  /** One UDP datagram, parsed whole. */
  void datagram(byte[] bytes, int length) {
    link.count("bytes in", length);
    parser.datagram(bytes, 0, length, this);
  }

  /** Bytes from a TCP stream. */
  void stream(byte[] bytes, int length) {
    link.count("bytes in", length);
    parser.feed(bytes, 0, length, this);
  }

  @Override
  public void frame(Frame frame) {
    String k = key;
    if (k != null) {
      String why = check(frame, k);
      if (why != null) {
        link.count("dropped: " + why, 1);
        return;
      }
    }
    if (task.send(worker, new LinkMsg.Received(session, frame.system(), frame.component(), frame.message())) == SendResult.DROPPED) {
      link.count("dropped: worker busy", 1);
    }
    link.count("frames in", 1);
  }

  /** Why a frame on a link with a key is dropped, or null when its signature holds. */
  private @Nullable String check(Frame frame, String k) {
    Frame.Signature s = frame.signature();
    if (s == null) {
      return "unsigned";
    }
    byte[] hash;
    try {
      hash = task.keyedSha256(k, s.signedPart());
    } catch (IllegalArgumentException keyGone) {
      if (!keyGoneLogged) {
        keyGoneLogged = true; // once per run: every frame would say it again
        task.log().warn("mavlink: the signing key {} is no longer usable; the link drops every frame while it is gone", k);
      }
      return "key not usable"; // the key became unusable while the link ran (ECore reads keys at start only): nothing is taken
    }
    if (!MessageDigest.isEqual(Arrays.copyOf(hash, 6), s.signature())) {
      return "bad signature";
    }
    int stream = frame.system() << 16 | frame.component() << 8 | s.linkId();
    Long last = streams.get(stream);
    if ((last != null && s.timestamp() <= last) || (newest >= 0 && s.timestamp() < newest - LATEST_WINDOW)) {
      return "old timestamp";
    }
    streams.put(stream, s.timestamp());
    newest = Math.max(newest, s.timestamp());
    return null;
  }

  @Override
  public void dropped(Drop why) {
    link.count("dropped: " + why.counter(), 1);
  }
}
