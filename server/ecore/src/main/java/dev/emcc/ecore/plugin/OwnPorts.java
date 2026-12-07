package dev.emcc.ecore.plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * The server's own HTTP and HTTPS ports, which no plugin's link may listen on (owner AMK A, 2026-12-02: a gmti TCP
 * server on the server's own port took it before the web server did, and emcc would not start).
 *
 * <p>A plugin opens its sockets itself, inside its connection task (ADR-0036), so ECore sees a port only once the task
 * has bound it. Two guards follow. First, until {@link #open} the connection tasks that plugins start wait without a
 * thread, so the web server always binds its ports first. Second, a task that then still listens on one of them over
 * TCP (it reports it with {@code TaskContext.listening}) has that socket closed and fails with "port 8080 is emcc's
 * own port"; a bind that the operating system refuses fails with its own message, to which ECore adds the server's
 * ports ({@link #hint}).
 *
 * <p>{@link #none()} (ECore without a web server, and its tests) is open, with no ports. Its lock is a leaf lock (rule
 * C4): the waiting starts run outside it.
 */
public final class OwnPorts {

  private Set<Integer> ports; // guarded by this
  private @Nullable List<Runnable> waiting; // guarded by this; null once open

  private OwnPorts(Set<Integer> ports, @Nullable List<Runnable> waiting) {
    this.ports = ports;
    this.waiting = waiting;
  }

  /** Open, with no ports: tasks start at once (ECore without a web server). */
  public static OwnPorts none() {
    return new OwnPorts(Set.of(), null);
  }

  /** Closed until {@link #open}: the server's web server has yet to bind its ports. */
  public static OwnPorts pending() {
    return new OwnPorts(Set.of(), new ArrayList<>());
  }

  /** The web server holds {@code held}: they are emcc's own from now on, and the tasks that waited start. Once. */
  public void open(Collection<Integer> held) {
    Set<Integer> set = Set.copyOf(held);
    List<Runnable> start;
    synchronized (this) {
      if (waiting == null) {
        return;
      }
      ports = set;
      start = waiting;
      waiting = null;
    }
    start.forEach(Runnable::run); // outside the lock: each launches a task
  }

  /** Runs {@code start} at once when open, else when {@link #open} is called. */
  void whenOpen(Runnable start) {
    synchronized (this) {
      if (waiting != null) {
        waiting.add(start);
        return;
      }
    }
    start.run();
  }

  /** Whether {@link #open} was called (or it never waited). */
  public synchronized boolean isOpen() {
    return waiting == null;
  }

  /** The ports, sorted; empty before {@link #open}. */
  public synchronized Set<Integer> ports() {
    return new TreeSet<>(ports);
  }

  /** Why a link may not listen on {@code port}: "port 8080 is emcc's own port"; null when it may. */
  @Nullable String refusal(int port) {
    synchronized (this) {
      if (!ports.contains(port)) {
        return null;
      }
    }
    return "port " + port + " is emcc's own port";
  }

  /** For a bind the operating system refused: " (emcc's own ports: 8080, 8443)", or empty without any. */
  String hint() {
    Set<Integer> sorted = ports();
    if (sorted.isEmpty()) {
      return "";
    }
    return sorted.stream().map(String::valueOf).collect(Collectors.joining(", ", sorted.size() == 1 ? " (emcc's own port: " : " (emcc's own ports: ", ")"));
  }
}
