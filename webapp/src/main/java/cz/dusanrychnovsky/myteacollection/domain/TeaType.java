package cz.dusanrychnovsky.myteacollection.domain;

public record TeaType(long id, String name, Long parentId) {

  public TeaType {
    if (id <= 0) {
      throw new IllegalArgumentException("Tea type ID must be positive.");
    }
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("Tea type name must not be blank.");
    }
    if (parentId != null && parentId <= 0) {
      throw new IllegalArgumentException("Parent tea type ID must be positive.");
    }
  }
}
