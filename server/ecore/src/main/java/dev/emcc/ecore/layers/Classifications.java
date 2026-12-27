package dev.emcc.ecore.layers;

import dev.emcc.sdk.model.SecurityLabel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The highest classification per labelling policy (ADR-0074 points 1 and 8): policies are one when
 * their names match ignoring case, and each policy's classifications rank by the configured order,
 * lowest first ({@code emc2.classifications.order}). A classification the order lacks ranks below
 * every known one, so it is the highest only where nothing known is seen; the first seen of equal
 * rank is kept.
 */
public final class Classifications {

  private final Map<String, List<String>> orders = new LinkedHashMap<>();

  /** @param orders each policy's classifications, lowest first */
  public Classifications(Map<String, List<String>> orders) {
    orders.forEach((policy, order) -> this.orders.putIfAbsent(key(policy), List.copyOf(order)));
  }

  /** The highest of each policy among {@code labels}, policies in the order first seen. */
  public List<LayerFile.Classification> highest(Iterable<SecurityLabel> labels) {
    Map<String, LayerFile.Classification> highest = new LinkedHashMap<>();
    for (SecurityLabel label : labels) {
      add(highest, new LayerFile.Classification(label.policyIdentifier().name(), label.classification()));
    }
    return List.copyOf(highest.values());
  }

  /** Both lists together, the higher per policy kept: what a dialog shows. */
  public List<LayerFile.Classification> higher(List<LayerFile.Classification> a, List<LayerFile.Classification> b) {
    Map<String, LayerFile.Classification> highest = new LinkedHashMap<>();
    List<LayerFile.Classification> all = new ArrayList<>(a);
    all.addAll(b);
    all.forEach(c -> add(highest, c));
    return List.copyOf(highest.values());
  }

  private void add(Map<String, LayerFile.Classification> highest, LayerFile.Classification c) {
    String policy = key(c.policy());
    LayerFile.Classification seen = highest.get(policy);
    if (seen == null || rank(policy, c.classification()) > rank(policy, seen.classification())) {
      highest.put(policy, c);
    }
  }

  private int rank(String policy, String classification) {
    List<String> order = orders.getOrDefault(policy, List.of());
    for (int i = 0; i < order.size(); i++) {
      if (order.get(i).equalsIgnoreCase(classification)) {
        return i;
      }
    }
    return -1;
  }

  private static String key(String policy) {
    return policy.toLowerCase(Locale.ROOT);
  }
}
