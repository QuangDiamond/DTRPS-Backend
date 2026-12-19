package com.dtrps.modules.itinerary.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

/**
 * One of the "personalization" questions on the traveler preferences screen (purpose, style,
 * experience, memory...), set once and reused for every new trip plan. Admin can reorder, relabel,
 * disable or add new questions.
 */
@Entity
@Table(name = "preference_questions")
@Getter
@Setter
public class PreferenceQuestion {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "question_id")
  private Long questionId;

  @Column(name = "code", nullable = false, unique = true, length = 50)
  private String code;

  @Column(name = "icon", length = 50)
  private String icon;

  @Column(name = "title", nullable = false, length = 200)
  private String title;

  @Column(name = "subtitle", length = 300)
  private String subtitle;

  @ColumnDefault("0")
  @Column(name = "sort_order", nullable = false)
  private int sortOrder;

  @ColumnDefault("true")
  @Column(name = "active", nullable = false)
  private boolean active = true;
}
