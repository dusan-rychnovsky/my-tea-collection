package cz.dusanrychnovsky.myteacollection.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeaTypeHierarchyTests {

  private static final TeaType ROOT = new TeaType(101, "Family", null);
  private static final TeaType STYLE = new TeaType(205, "Style", 101L);
  private static final TeaType LEAF = new TeaType(309, "Leaf", 205L);
  private static final TeaType OTHER = new TeaType(407, "Other", null);

  @Test
  void expandsArbitraryCatalogAcrossAllAncestorLevels() {
    var hierarchy = new TeaTypeHierarchy(List.of(LEAF, STYLE, ROOT, OTHER));

    assertEquals(Set.of(ROOT, STYLE, LEAF, OTHER), hierarchy.expand(Set.of(309L, 407L)));
  }

  @Test
  void keepsAnImmutableSnapshotIndependentOfSourceCollection() {
    var catalog = new ArrayList<>(List.of(ROOT, STYLE));
    var hierarchy = new TeaTypeHierarchy(catalog);
    catalog.clear();

    var expanded = hierarchy.expand(Set.of(205L));
    assertEquals(Set.of(ROOT, STYLE), expanded);
    assertThrows(UnsupportedOperationException.class, expanded::clear);
  }

  @Test
  void rejectsMissingParents() {
    var ex = assertThrows(IllegalArgumentException.class,
      () -> new TeaTypeHierarchy(List.of(STYLE)));

    assertTrue(ex.getMessage().contains("parent"));
    assertTrue(ex.getMessage().contains("101"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void rejectsCycles(boolean selfReference) {
    var first = new TeaType(1, "One", selfReference ? 1L : 2L);
    var catalog = selfReference ? List.of(first) : List.of(first, new TeaType(2, "Two", 1L));

    var ex = assertThrows(IllegalArgumentException.class, () -> new TeaTypeHierarchy(catalog));

    assertTrue(ex.getMessage().contains("cycle"));
  }

  @Test
  void rejectsDuplicateIds() {
    var ex = assertThrows(IllegalArgumentException.class,
      () -> new TeaTypeHierarchy(List.of(ROOT, new TeaType(101, "Another family", null))));

    assertTrue(ex.getMessage().contains("Duplicate tea type ID"));
  }

  @Test
  void rejectsDuplicateNames() {
    var ex = assertThrows(IllegalArgumentException.class,
      () -> new TeaTypeHierarchy(List.of(ROOT, new TeaType(999, "Family", null))));

    assertTrue(ex.getMessage().contains("Duplicate tea type name"));
  }

  @Test
  void rejectsUnknownSelectedTypesRatherThanOmittingThem() {
    var hierarchy = new TeaTypeHierarchy(List.of(ROOT));

    var ex = assertThrows(IllegalArgumentException.class, () -> hierarchy.expand(Set.of(101L, 999L)));

    assertTrue(ex.getMessage().contains("999"));
  }

  @Test
  void rejectsNullCatalogOrEntry() {
    assertThrows(IllegalArgumentException.class, () -> new TeaTypeHierarchy(null));
    var catalog = new ArrayList<TeaType>();
    catalog.add(null);
    assertThrows(IllegalArgumentException.class, () -> new TeaTypeHierarchy(catalog));
  }
}
