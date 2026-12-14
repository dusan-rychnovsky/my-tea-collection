package cz.dusanrychnovsky.myteacollection.integration;

import cz.dusanrychnovsky.myteacollection.persistence.*;
import cz.dusanrychnovsky.myteacollection.domain.Price;
import cz.dusanrychnovsky.myteacollection.tea.ingest.TeaRecord;
import cz.dusanrychnovsky.myteacollection.util.users.CreateUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

import static cz.dusanrychnovsky.myteacollection.util.ClassLoaderUtils.toFile;
import static cz.dusanrychnovsky.myteacollection.tea.ingest.TeaRecord.loadFrom;
import static java.util.stream.Collectors.toSet;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(locations = "classpath:application-test.properties")
class AddTeaIT {

  private static final String TEST_USER_EMAIL = "testuser@example.com";
  private static final String TEST_USER_ROLE = "USER";

  @Autowired
  private MockMvc mvc;

  @Autowired
  private CreateUser createUser;

  @Autowired
  private TeaRepository teaRepository;

  @Autowired
  private VendorRepository vendorRepository;

  @Autowired
  private TeaTypeRepository teaTypeRepository;

  @BeforeEach
  void setup() throws IOException {
    createUser.run(TEST_USER_EMAIL, "pwd", "Dušan", "Rychnovský");
  }

  @Test
  @Transactional
  void teaAdd_displaysTeaAddForm() throws Exception {
    var result = mvc.perform(get("/teas/add")
      .with(user(TEST_USER_EMAIL).roles(TEST_USER_ROLE)))
      .andExpect(status().isOk())
      .andExpect(view().name("tea-add"));

    ITUtils.containsStrings(result, "parent types are added automatically");
  }

  @Test
  @Transactional
  void teaAdd_withoutAuthentication_redirectsToLogin() throws Exception {
    mvc.perform(get("/teas/add"))
      .andExpect(status().isFound())
      .andExpect(redirectedUrl("http://localhost/login"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @Transactional
  void addTea_specificOrLegacyTypes_insertsNewTeaAndRedirectsToTeaView(boolean includeAncestors)
    throws Exception {
    var vendors = vendorRepository.findAll();
    var typeIds = includeAncestors ? new String[]{"25", "27"} : new String[]{"27"};

    var tea = loadFrom(toFile("teas/01"));
    var firstImage = new MockMultipartFile(
      "images", "01.jpg", "image/jpeg", Files.readAllBytes(toFile("teas/01/01.jpg").toPath()));
    var secondImage = new MockMultipartFile(
      "images", "02.jpg", "image/jpeg", Files.readAllBytes(toFile("teas/01/02.jpg").toPath()));

    mvc.perform(validSubmission(tea, firstImage, secondImage)
      .param("vendorId", toVendorId(tea.getVendor(), vendors))
      .param("teaTypes", typeIds))
      .andExpect(status().isFound())
      .andExpect(redirectedUrl("/teas/meetea-doubleshot-2022"));

    var teaEntity = teaRepository.findAll().stream()
      .filter(entity -> tea.getName().equals(entity.getName()))
      .findFirst()
      .orElseThrow(() -> new IllegalStateException("Tea not found in DB"));

    assertEquals(tea.getUrl(), teaEntity.getUrl());
    assertEquals(tea.getName(), teaEntity.getName());
    assertEquals(tea.getTitle(), teaEntity.getTitle());
    assertEquals(tea.getDescription(), teaEntity.getDescription());
    assertEquals("meetea-doubleshot-2022", teaEntity.getSlug());

    assertEquals(tea.getVendor(), teaEntity.getVendor().getName());
    assertEquals(
      Set.of("Dark Tea", "Shu Puerh"),
      teaEntity.getTypes().stream()
        .map(TeaTypeEntity::getName)
        .collect(toSet())
    );

    assertEquals(tea.getOrigin(), teaEntity.getScope().getOrigin());
    assertEquals(tea.getCultivar(), teaEntity.getScope().getCultivar());
    assertEquals(tea.getSeason(), teaEntity.getScope().getSeason());
    assertEquals(tea.getElevation(), teaEntity.getScope().getElevation());

    assertEquals(Price.parse(tea.getPrice()).map(Price::amountPerGram).orElse(null), teaEntity.getPrice());

    assertEquals(tea.getBrewingInstructions(), teaEntity.getBrewingInstructions());
    assertTrue(teaEntity.isInStock());
    assertEquals(2, teaEntity.getImages().size());
  }

  @Test
  @Transactional
  void addTea_duplicateSlug_showsFormErrorAndDoesNotInsertSecondTea() throws Exception {
    var tea = loadFrom(toFile("teas/01"));
    var imageBytes = Files.readAllBytes(toFile("teas/01/01.jpg").toPath());
    var vendorId = toVendorId(tea.getVendor(), vendorRepository.findAll());
    var typeIds = toTeaTypeIds(tea.getTypes(), teaTypeRepository.findAll());

    mvc.perform(validSubmission(tea, new MockMultipartFile("images", "01.jpg", "image/jpeg", imageBytes))
      .param("vendorId", vendorId)
      .param("teaTypes", typeIds))
      .andExpect(status().isFound());

    var result = mvc.perform(validSubmission(
        tea, new MockMultipartFile("images", "01.jpg", "image/jpeg", imageBytes))
      .param("vendorId", vendorId)
      .param("teaTypes", typeIds))
      .andExpect(status().isOk())
      .andExpect(view().name("tea-add"));

    ITUtils.containsStrings(result, "meetea-doubleshot-2022", "already exists");
    assertEquals(1, teaRepository.count());
  }

  @Test
  @Transactional
  void addTea_blankTitle_showsFormError() throws Exception {
    var tea = loadFrom(toFile("teas/01"));
    var image = new MockMultipartFile(
      "images", "01.jpg", "image/jpeg", Files.readAllBytes(toFile("teas/01/01.jpg").toPath()));

    var result = mvc.perform(multipart("/teas/add")
      .file(image)
      .with(user(TEST_USER_EMAIL).roles(TEST_USER_ROLE))
      .with(csrf())
      .param("url", tea.getUrl())
      .param("name", tea.getName())
      .param("title", "")
      .param("description", tea.getDescription())
      .param("vendorId", toVendorId(tea.getVendor(), vendorRepository.findAll()))
      .param("teaTypes", toTeaTypeIds(tea.getTypes(), teaTypeRepository.findAll())))
      .andExpect(status().isOk())
      .andExpect(view().name("tea-add"));

    ITUtils.containsStrings(result, "title must not be blank");
    assertEquals(0, teaRepository.count());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @Transactional
  void addTea_noImages_insertsNewTeaAndRedirectsToTeaView(boolean emptyImagePart) throws Exception {
    var tea = loadFrom(toFile("teas/01"));
    var request = validSubmission(tea);
    if (emptyImagePart) {
      request.file(new MockMultipartFile("images", "", "application/octet-stream", new byte[0]));
    }

    mvc.perform(request
      .param("vendorId", toVendorId(tea.getVendor(), vendorRepository.findAll()))
      .param("teaTypes", toTeaTypeIds(tea.getTypes(), teaTypeRepository.findAll())))
      .andExpect(status().isFound())
      .andExpect(redirectedUrl("/teas/meetea-doubleshot-2022"));

    var savedTea = teaRepository.findBySlug("meetea-doubleshot-2022").orElseThrow();
    assertTrue(savedTea.getImages().isEmpty());
    assertEquals(1, teaRepository.count());

    var view = mvc.perform(get("/teas/" + savedTea.getSlug()))
      .andExpect(status().isOk());
    ITUtils.containsStrings(view, "src=\"/img/no-image.jpg\"");
  }

  @Test
  @Transactional
  void addTea_negativePrice_showsFormError() throws Exception {
    var tea = loadFrom(toFile("teas/01"));
    var image = new MockMultipartFile(
      "images", "01.jpg", "image/jpeg", Files.readAllBytes(toFile("teas/01/01.jpg").toPath()));

    var result = mvc.perform(multipart("/teas/add")
      .file(image)
      .with(user(TEST_USER_EMAIL).roles(TEST_USER_ROLE))
      .with(csrf())
      .param("url", tea.getUrl())
      .param("name", tea.getName())
      .param("title", tea.getTitle())
      .param("description", tea.getDescription())
      .param("vendorId", toVendorId(tea.getVendor(), vendorRepository.findAll()))
      .param("teaTypes", toTeaTypeIds(tea.getTypes(), teaTypeRepository.findAll()))
      .param("price", "-5"))
      .andExpect(status().isOk())
      .andExpect(view().name("tea-add"));

    ITUtils.containsStrings(result, "must be non-negative");
    assertEquals(0, teaRepository.count());
  }

  @Test
  @Transactional
  void addTea_blankSeason_persistsNullSeason() throws Exception {
    var tea = loadFrom(toFile("teas/01"));
    var image = new MockMultipartFile(
      "images", "01.jpg", "image/jpeg", Files.readAllBytes(toFile("teas/01/01.jpg").toPath()));

    mvc.perform(validSubmission(tea, "", image)
      .param("vendorId", toVendorId(tea.getVendor(), vendorRepository.findAll()))
      .param("teaTypes", toTeaTypeIds(tea.getTypes(), teaTypeRepository.findAll())))
      .andExpect(status().isFound())
      .andExpect(redirectedUrl("/teas/meetea-doubleshot"));

    var savedTea = teaRepository.findAll().stream().findFirst().orElseThrow();
    assertEquals("Doubleshot", savedTea.getTitle());
    assertNull(savedTea.getScope().getSeason());
  }

  @Test
  @Transactional
  void addTea_multipleSeasonYears_showsFormError() throws Exception {
    var tea = loadFrom(toFile("teas/01"));
    var image = new MockMultipartFile(
      "images", "01.jpg", "image/jpeg", Files.readAllBytes(toFile("teas/01/01.jpg").toPath()));

    var result = mvc.perform(validSubmission(tea, "Spring 2021 and 2022", image)
      .param("vendorId", toVendorId(tea.getVendor(), vendorRepository.findAll()))
      .param("teaTypes", toTeaTypeIds(tea.getTypes(), teaTypeRepository.findAll())))
      .andExpect(status().isOk())
      .andExpect(view().name("tea-add"));

    ITUtils.containsStrings(result, "at most one exact year", "2021", "2022");
    assertEquals(0, teaRepository.count());
  }

  private String[] toTeaTypeIds(Set<String> teaTypeNames, List<TeaTypeEntity> entities) {
    return entities.stream()
      .filter(type -> teaTypeNames.contains(type.getName()))
      .map(type -> String.valueOf(type.getId()))
      .toArray(String[]::new);
  }

  private MockMultipartHttpServletRequestBuilder validSubmission(TeaRecord tea, MockMultipartFile... images) {
    return validSubmission(tea, tea.getSeason(), images);
  }

  private MockMultipartHttpServletRequestBuilder validSubmission(
    TeaRecord tea, String season, MockMultipartFile... images) {
    var request = multipart("/teas/add");
    for (var image : images) {
      request.file(image);
    }
    request.with(user(TEST_USER_EMAIL).roles(TEST_USER_ROLE));
    request.with(csrf());
    request.param("url", tea.getUrl());
    request.param("name", tea.getName());
    request.param("title", tea.getTitle());
    request.param("description", tea.getDescription());
    request.param("origin", tea.getOrigin());
    request.param("cultivar", tea.getCultivar());
    if (season != null) {
      request.param("season", season);
    }
    request.param("elevation", tea.getElevation());
    request.param("price", tea.getPrice());
    request.param("brewingInstructions", tea.getBrewingInstructions());
    return request;
  }

  private String toVendorId(String vendorName, List<VendorEntity> vendors) {
    return vendors.stream()
      .filter(vendor -> vendor.getName().equals(vendorName))
      .map(vendor -> String.valueOf(vendor.getId()))
      .findFirst()
      .orElseThrow(() -> new IllegalArgumentException("Vendor not found: " + vendorName));
  }
}
