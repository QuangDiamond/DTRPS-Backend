package com.dtrps.modules.itinerary.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * A group of selectable options shown on a traveler-facing form (companion type, budget tier,
 * travel pace, dining style...). Admin edits the options inside a group; the group itself is
 * fixed code, created once per concept.
 */
@Entity
@Table(name = "form_option_groups")
@Getter
@Setter
public class FormOptionGroup {
  @Id
  @Column(name = "group_code", length = 50)
  private String groupCode;

  @Column(name = "label", nullable = false, length = 100)
  private String label;
}
