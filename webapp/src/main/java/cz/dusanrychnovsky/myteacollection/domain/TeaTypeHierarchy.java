package cz.dusanrychnovsky.myteacollection.domain;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * An immutable catalog snapshot, validated before it can be used to classify a tea.
 */
public final class TeaTypeHierarchy {

  private final Map<Long, TeaType> typesById;

  public TeaTypeHierarchy(Collection<TeaType> types) {
    if (types == null) {
      throw new IllegalArgumentException("Tea type hierarchy must not be null.");
    }
    var indexed = new HashMap<Long, TeaType>();
    var names = new HashSet<String>();
    for (var type : types) {
      if (type == null) {
        throw new IllegalArgumentException("Tea type hierarchy must not contain null.");
      }
      if (indexed.putIfAbsent(type.id(), type) != null) {
        throw new IllegalArgumentException("Duplicate tea type ID: " + type.id());
      }
      if (!names.add(type.name())) {
        throw new IllegalArgumentException("Duplicate tea type name: " + type.name());
      }
    }
    typesById = Map.copyOf(indexed);
    for (var id : typesById.keySet()) {
      ancestorsOf(id);
    }
  }

  public Set<TeaType> expand(Set<Long> selectedIds) {
    if (selectedIds == null || selectedIds.isEmpty()) {
      throw new IllegalArgumentException("Tea must have at least one type.");
    }
    var expanded = new HashSet<TeaType>();
    for (var id : selectedIds) {
      if (id == null) {
        throw new IllegalArgumentException("Tea type IDs must not contain null.");
      }
      expanded.addAll(ancestorsOf(id));
    }
    return Set.copyOf(expanded);
  }

  private Set<TeaType> ancestorsOf(long id) {
    var type = typesById.get(id);
    if (type == null) {
      throw new IllegalArgumentException("Invalid tea type ID: " + id);
    }
    var ancestors = new HashSet<TeaType>();
    while (true) {
      if (!ancestors.add(type)) {
        throw new IllegalArgumentException("Tea type hierarchy contains a cycle at ID: " + type.id());
      }
      if (type.parentId() == null) {
        return Set.copyOf(ancestors);
      }
      var parent = typesById.get(type.parentId());
      if (parent == null) {
        throw new IllegalArgumentException(
          "Missing parent tea type ID " + type.parentId() + " for type ID " + type.id());
      }
      type = parent;
    }
  }
}
