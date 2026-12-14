package cz.dusanrychnovsky.myteacollection.domain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertThrows;

class TeaTypeTests {

  @ParameterizedTest
  @ValueSource(longs = {0, -1})
  void rejectsNonPositiveIds(long id) {
    assertThrows(IllegalArgumentException.class, () -> new TeaType(id, "Style", null));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" "})
  void rejectsBlankNames(String name) {
    assertThrows(IllegalArgumentException.class, () -> new TeaType(1, name, null));
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1})
  void rejectsNonPositiveParentIds(long parentId) {
    assertThrows(IllegalArgumentException.class, () -> new TeaType(1, "Style", parentId));
  }
}
