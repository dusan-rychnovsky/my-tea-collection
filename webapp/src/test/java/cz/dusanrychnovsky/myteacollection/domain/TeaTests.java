package cz.dusanrychnovsky.myteacollection.domain;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeaTests {

  private static final TeaScope SCOPE = new TeaScope(
    Optional.of(new Season("Spring 2024")), "Da Ye Zhong", "Yunnan", "1500m");
  private static final List<byte[]> IMAGES = List.of(new byte[]{1, 2});
  private static final Long VENDOR_ID = 2L;
  private static final TeaType BLEND = new TeaType(1, "Blend", null);
  private static final TeaType CHEN_PI = new TeaType(2, "Chen Pi", 1L);
  private static final TeaType WHITE_TEA = new TeaType(4, "White Tea", null);
  private static final TeaType BAI_MU_DAN = new TeaType(5, "Bai Mu Dan", 4L);
  private static final TeaType SHOU_MEI = new TeaType(6, "Shou Mei", 4L);
  private static final TeaType RED_TEA = new TeaType(23, "Red Tea", null);
  private static final TeaType DIAN_HONG = new TeaType(24, "Dian Hong", 23L);
  private static final TeaType DARK_TEA = new TeaType(25, "Dark Tea", null);
  private static final TeaType SHU_PUERH = new TeaType(27, "Shu Puerh", 25L);
  private static final TeaTypeHierarchy TYPE_HIERARCHY = new TeaTypeHierarchy(List.of(
    BLEND, CHEN_PI, WHITE_TEA, BAI_MU_DAN, SHOU_MEI, RED_TEA, DIAN_HONG, DARK_TEA, SHU_PUERH));
  private static final Set<Long> TYPE_IDS = Set.of(DARK_TEA.id());
  private static final Set<Long> TAG_IDS = Set.of();

  private static Tea tea(
    String title, String name, String description, String url, TeaScope scope, List<byte[]> images) {
    return new Tea(title, name, description, url, scope, new Price(5f), "95°C", true,
      VENDOR_ID, TYPE_IDS, TYPE_HIERARCHY, TAG_IDS, images);
  }

  private static Tea teaWithRefs(Long vendorId, Set<Long> typeIds, Set<Long> tagIds) {
    return new Tea("Title", "name", "desc", "https://example.com/y", SCOPE,
      new Price(5f), "95°C", true, vendorId, typeIds, TYPE_HIERARCHY, tagIds, IMAGES);
  }

  private static Tea validTea() {
    return tea(
      "Luminary Misfit", "Some name", "A fruity puerh.",
      "https://meileaf.com/tea/luminary-misfit", SCOPE, IMAGES);
  }

  @Test
  void constructs_whenAllInvariantsHold() {
    assertDoesNotThrow(TeaTests::validTea);
  }

  @Test
  void allowsBlankName() {
    assertDoesNotThrow(() -> tea("Title", "", "desc", "https://example.com/y", SCOPE, IMAGES));
  }

  @Test
  void rejectsBlankTitle() {
    var ex = assertThrows(IllegalArgumentException.class, () ->
      tea("  ", "name", "desc", "https://example.com/y", SCOPE, IMAGES));
    assertTrue(ex.getMessage().contains("title"));
  }

  @Test
  void rejectsNullTitle() {
    assertThrows(IllegalArgumentException.class, () ->
      tea(null, "name", "desc", "https://example.com/y", SCOPE, IMAGES));
  }

  @Test
  void rejectsBlankDescription() {
    var ex = assertThrows(IllegalArgumentException.class, () ->
      tea("Title", "name", "", "https://example.com/y", SCOPE, IMAGES));
    assertTrue(ex.getMessage().contains("description"));
  }

  @Test
  void rejectsBlankUrl() {
    var ex = assertThrows(IllegalArgumentException.class, () ->
      tea("Title", "name", "desc", "  ", SCOPE, IMAGES));
    assertTrue(ex.getMessage().contains("url"));
  }

  @Test
  void rejectsMalformedUrl() {
    var ex = assertThrows(IllegalArgumentException.class, () ->
      tea("Title", "name", "desc", "not-a-url", SCOPE, IMAGES));
    assertTrue(ex.getMessage().contains("url"));
  }

  @Test
  void rejectsNullScope() {
    assertThrows(IllegalArgumentException.class, () ->
      tea("Title", "name", "desc", "https://example.com/y", null, IMAGES));
  }

  @Test
  void allowsEmptyImages() {
    assertDoesNotThrow(() ->
      tea("Title", "name", "desc", "https://example.com/y", SCOPE, List.of()));
  }

  @Test
  void rejectsNullImages() {
    assertThrows(IllegalArgumentException.class, () ->
      tea("Title", "name", "desc", "https://example.com/y", SCOPE, null));
  }

  @Test
  void rejectsNullVendor() {
    var ex = assertThrows(IllegalArgumentException.class, () ->
      teaWithRefs(null, TYPE_IDS, TAG_IDS));
    assertTrue(ex.getMessage().contains("vendor"));
  }

  @Test
  void rejectsEmptyTypes() {
    var ex = assertThrows(IllegalArgumentException.class, () ->
      teaWithRefs(VENDOR_ID, Set.of(), TAG_IDS));
    assertTrue(ex.getMessage().contains("type"));
  }

  @Test
  void rejectsNullTypes() {
    var ex = assertThrows(IllegalArgumentException.class, () ->
      teaWithRefs(VENDOR_ID, null, TAG_IDS));
    assertTrue(ex.getMessage().contains("type"));
  }

  @Test
  void rejectsNullTypeHierarchy() {
    assertThrows(IllegalArgumentException.class, () -> new Tea(
      "Title", "name", "desc", "https://example.com/y", SCOPE, new Price(5f), "95°C", true,
      VENDOR_ID, TYPE_IDS, null, TAG_IDS, IMAGES));
  }

  @Test
  void expandsTypesAcrossIndependentBranches() {
    var tea = teaWithRefs(VENDOR_ID, Set.of(SHU_PUERH.id(), CHEN_PI.id()), TAG_IDS);

    assertEquals(Set.of(DARK_TEA, SHU_PUERH, BLEND, CHEN_PI), tea.getTypes());
  }

  @Test
  void acceptsRedundantAncestorsAndDeduplicatesSharedParents() {
    var tea = teaWithRefs(
      VENDOR_ID, Set.of(WHITE_TEA.id(), BAI_MU_DAN.id(), SHOU_MEI.id()), TAG_IDS);
    var minimalTea = teaWithRefs(VENDOR_ID, Set.of(BAI_MU_DAN.id(), SHOU_MEI.id()), TAG_IDS);

    assertEquals(Set.of(WHITE_TEA, BAI_MU_DAN, SHOU_MEI), tea.getTypes());
    assertEquals(tea.getTypes(), minimalTea.getTypes());
  }

  @Test
  void broadTypeDoesNotInferDescendants() {
    assertEquals(Set.of(DARK_TEA), validTea().getTypes());
  }

  @Test
  void expandedTypesAreImmutableAndIndependentOfInput() {
    var types = new HashSet<>(Set.of(DIAN_HONG.id()));
    var tea = teaWithRefs(VENDOR_ID, types, TAG_IDS);
    types.clear();

    assertEquals(Set.of(RED_TEA, DIAN_HONG), tea.getTypes());
    assertThrows(UnsupportedOperationException.class, () -> tea.getTypes().clear());
  }

  @Test
  void rejectsNullTypeWithinSelection() {
    var types = new HashSet<>(TYPE_IDS);
    types.add(null);

    assertThrows(IllegalArgumentException.class, () -> teaWithRefs(VENDOR_ID, types, TAG_IDS));
  }

  @Test
  void rejectsNullTags() {
    var ex = assertThrows(IllegalArgumentException.class, () ->
      teaWithRefs(VENDOR_ID, TYPE_IDS, null));
    assertTrue(ex.getMessage().contains("tags"));
  }

  @Test
  void allowsEmptyTags() {
    assertDoesNotThrow(() -> teaWithRefs(VENDOR_ID, TYPE_IDS, Set.of()));
  }
}
