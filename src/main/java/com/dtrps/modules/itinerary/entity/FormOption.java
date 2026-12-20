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
import java.util.Map;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One selectable option inside a {@link FormOptionGroup}. {@code extra} holds whatever extra
 * display fields the group's options carry (e.g. budget's estimate, pace's description) as a
 * small JSON object the frontend interprets per group — admin edits it as free-form key/value
 * pairs, no new column needed per field.
 */
@Entity
@Table(
    name = "form_options",
    uniqueConstraints = {
      @UniqueConstraint(
          name = "uq_form_option_group_code",
          columnNames = {"group_code", "option_code"})
    },
    indexes = {@Index(name = "idx_form_options_group", columnList = "group_code")})
@Getter
@Setter
public class FormOption {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "option_id")
  private Long optionId;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "group_code", referencedColumnName = "group_code", nullable = false)
  private FormOptionGroup group;

  @Column(name = "option_code", nullable = false, length = 50)
  private String optionCode;

  @Column(name = "label", nullable = false, length = 150)
  private String label;

  @Column(name = "icon", length = 50)
  private String icon;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "extra", columnDefinition = "jsonb")
  private Map<String, Object> extra;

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
