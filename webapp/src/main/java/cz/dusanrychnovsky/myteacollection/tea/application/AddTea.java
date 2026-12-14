package cz.dusanrychnovsky.myteacollection.tea.application;

import cz.dusanrychnovsky.myteacollection.persistence.TagRepository;
import cz.dusanrychnovsky.myteacollection.persistence.TeaRepository;
import cz.dusanrychnovsky.myteacollection.persistence.TeaTypeEntity;
import cz.dusanrychnovsky.myteacollection.persistence.TeaTypeRepository;
import cz.dusanrychnovsky.myteacollection.persistence.VendorRepository;
import cz.dusanrychnovsky.myteacollection.persistence.users.UserRepository;
import cz.dusanrychnovsky.myteacollection.domain.Tea;
import cz.dusanrychnovsky.myteacollection.domain.TeaSlug;
import cz.dusanrychnovsky.myteacollection.domain.TeaType;
import cz.dusanrychnovsky.myteacollection.domain.TeaTypeHierarchy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;

import static cz.dusanrychnovsky.myteacollection.util.MapUtils.mapAll;
import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;

/**
 * Application service for the "add a tea" use case, shared by the web and ingest inbound
 * adapters. Loads a domain hierarchy snapshot from the database and builds the domain {@link Tea}
 * (which validates selected type IDs, expands ancestors and enforces its own invariants), validates
 * that the referenced vendor / tags and the owner exist, maps the tea to a persistence entity and
 * saves it, returning the new tea's id and slug.
 */
@Service
public class AddTea {

  private final TeaRepository teaRepository;
  private final UserRepository userRepository;
  private final VendorRepository vendorRepository;
  private final TeaTypeRepository teaTypeRepository;
  private final TagRepository tagRepository;

  @Autowired
  public AddTea(
    TeaRepository teaRepository,
    UserRepository userRepository,
    VendorRepository vendorRepository,
    TeaTypeRepository teaTypeRepository,
    TagRepository tagRepository) {

    this.teaRepository = teaRepository;
    this.userRepository = userRepository;
    this.vendorRepository = vendorRepository;
    this.teaTypeRepository = teaTypeRepository;
    this.tagRepository = tagRepository;
  }

  @Transactional
  public AddedTea handle(AddTeaCommand command) {
    var typesById = teaTypeRepository.findAll().stream()
      .collect(toMap(TeaTypeEntity::getId, identity()));
    var hierarchy = new TeaTypeHierarchy(typesById.values().stream()
      .map(type -> new TeaType(
        type.getId(), type.getName(), type.hasParent() ? type.getParent().getId() : null))
      .toList());

    var tea = new Tea(
      command.title(),
      command.name(),
      command.description(),
      command.url(),
      command.scope(),
      command.price(),
      command.brewingInstructions(),
      command.inStock(),
      command.vendorId(),
      command.typeIds(),
      hierarchy,
      command.tagIds(),
      command.images());

    var user = userRepository.findById(command.userId())
      .orElseThrow(() -> new IllegalArgumentException("Invalid user ID: " + command.userId()));

    var vendor = vendorRepository.findById(tea.getVendorId())
      .orElseThrow(() -> new IllegalArgumentException("Invalid vendor ID: " + tea.getVendorId()));

    var slug = TeaSlug.from(tea, vendor.getName());
    if (teaRepository.existsBySlug(slug.value())) {
      throw new IllegalArgumentException("A tea with slug '" + slug.value() + "' already exists.");
    }

    var types = mapAll(typesById, tea.getTypeIds());

    var tags = new HashSet<>(tagRepository.findAllById(tea.getTagIds()));
    if (tags.size() != tea.getTagIds().size()) {
      throw new IllegalArgumentException("One or more tag IDs are invalid: " + tea.getTagIds());
    }

    var saved = teaRepository.save(TeaMapper.toEntity(tea, slug, user, vendor, types, tags));
    return new AddedTea(saved.getId(), slug);
  }
}
