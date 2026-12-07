package dev.emcc.plugins.uavsimulation;

import dev.emcc.sdk.Cancellable;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.store.ObjectQuery;
import dev.emcc.sdk.store.Store;
import dev.emcc.sdk.store.StoreUpdate;
import dev.emcc.sdk.testkit.FakePluginContext;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * The fake context with its store watched (criterion 34): each subscription's query, whether it was
 * ended, and every update the worker took from it; each query. The test kit shows none of this, so the
 * plugin gets a {@link PluginContext} that hands out this store and passes everything else to the fake.
 */
final class StoreSpy {

  /** One subscription: its query, the updates delivered to the worker, and whether it was ended. */
  static final class Subscription {
    final ObjectQuery query;
    final List<StoreUpdate> delivered = new ArrayList<>();
    boolean cancelled;

    Subscription(ObjectQuery query) {
      this.query = query;
    }
  }

  final List<Subscription> subscriptions = new ArrayList<>();
  final List<ObjectQuery> queries = new ArrayList<>();
  /** Each query's timeout, beside {@link #queries}. */
  final List<java.time.Duration> timeouts = new ArrayList<>();

  /** The subscriptions not ended. */
  List<Subscription> active() {
    return subscriptions.stream().filter(s -> !s.cancelled).toList();
  }

  /** {@code ctx} with this spy on its store. */
  PluginContext around(FakePluginContext ctx) {
    Store store = (Store) Proxy.newProxyInstance(Store.class.getClassLoader(), new Class<?>[] {Store.class}, (proxy, method, args) -> {
      switch (method.getName()) {
        case "subscribe" -> {
          var s = new Subscription((ObjectQuery) args[0]);
          subscriptions.add(s);
          @SuppressWarnings("unchecked")
          Function<StoreUpdate, Object> toMessage = (Function<StoreUpdate, Object>) args[2];
          Function<StoreUpdate, Object> counted = u -> {
            s.delivered.add(u);
            return toMessage.apply(u);
          };
          Cancellable real = (Cancellable) call(method, ctx.store(), new Object[] {args[0], args[1], counted});
          return (Cancellable) () -> {
            s.cancelled = true;
            real.cancel();
          };
        }
        case "query" -> {
          queries.add((ObjectQuery) args[0]);
          timeouts.add((java.time.Duration) args[1]);
          return call(method, ctx.store(), args);
        }
        default -> {
          return call(method, ctx.store(), args);
        }
      }
    });
    return (PluginContext) Proxy.newProxyInstance(PluginContext.class.getClassLoader(), new Class<?>[] {PluginContext.class},
        (proxy, method, args) -> method.getName().equals("store") && method.getParameterCount() == 0 ? store : call(method, ctx, args));
  }

  private static Object call(Method method, Object target, Object[] args) throws Throwable {
    try {
      return method.invoke(target, args);
    } catch (InvocationTargetException e) {
      throw e.getCause();
    }
  }
}
