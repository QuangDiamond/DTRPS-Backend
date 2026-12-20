package com.dtrps.modules.itinerary.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import com.dtrps.modules.itinerary.dto.RecommendationOptionConfig;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One answer choice under a {@link PreferenceQuestion}. The code is what gets stored/validated. */
@Entity
@Table(
    name = "preference_question_options",
    uniqueConstraints = {
      @UniqueConstraint(
          name = "uq_pref_question_option_code",
          columnNames = {"question_id", "code"})
    },
    indexes = {@Index(name = "idx_pref_question_options_question", columnList = "question_id")})
@Getter
@Setter
public class PreferenceQuestionOption {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "option_id")
  private Long optionId;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "question_id", nullable = false)
  private PreferenceQuestion question;

  @Column(name = "code", nullable = false, length = 50)
  private String code;

  @Column(name = "emoji", length = 10)
  private String emoji;

  @Column(name = "label", nullable = false, length = 150)
  private String label;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "recommendation_config", columnDefinition = "jsonb")
  private RecommendationOptionConfig recommendationConfig;

  @ColumnDefault("0")
  @Column(name = "sort_order", nullable = false)
  private int sortOrder;

  @ColumnDefault("true")
  @Column(name = "active", nullable = false)
  private boolean active = true;
}
