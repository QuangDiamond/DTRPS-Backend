package com.dtrps.modules.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.dtrps.modules.admin.dto.AuditDtos.AuditFilters;
import com.dtrps.modules.admin.entity.SystemSetting;
import com.dtrps.modules.admin.repository.AuditLogRepository;
import com.dtrps.modules.admin.repository.SystemSettingRepository;
import com.dtrps.modules.notification.service.NotificationService;
import com.dtrps.modules.user.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Unit test AuditLogQueryService.filters (UTC034–UTC035), SystemSettingsService.markPayOsWebhook /
 * payOsLastWebhookAt (UTC036–UTC039) — sheet Admin trong Report5.1.
 */
@ExtendWith(MockitoExtension.class)
class AdminExtraTest {
  private static final Instant NOW = Instant.parse("2026-12-19T03:00:00Z");
  private static final String KEY = "internal.payos_last_webhook_at";

  @Nested
  @DisplayName("AuditLogQueryService.filters")
  class Filters {
    @Mock private AuditLogRepository logs;

    @Test
    @DisplayName("UTC034 Log has 2 actions and 2 actors → filter lists both, actor columns mapped to id/name/email")
    void listsActionsAndActors() {
      when(logs.findDistinctActions()).thenReturn(List.of("PARTNER_APPROVED", "PAYOS_JOB"));
      when(logs.findActors())
          .thenReturn(
              List.of(
                  new Object[] {1L, "Nam Admin", "admin@smarttravel.vn"},
                  new Object[] {2L, "Lan Admin", "lan@smarttravel.vn"}));

      AuditFilters result = new AuditLogQueryService(logs).filters();

      assertThat(result.actions()).containsExactly("PARTNER_APPROVED", "PAYOS_JOB");
      assertThat(result.actors()).hasSize(2);
      assertThat(result.actors().get(0).id()).isEqualTo(1L);
      assertThat(result.actors().get(0).name()).isEqualTo("Nam Admin");
      assertThat(result.actors().get(1).email()).isEqualTo("lan@smarttravel.vn");
    }

    @Test
    @DisplayName("UTC035 Empty audit log → both lists empty")
    void emptyLog() {
      when(logs.findDistinctActions()).thenReturn(List.of());
      when(logs.findActors()).thenReturn(List.of());

      AuditFilters result = new AuditLogQueryService(logs).filters();

      assertThat(result.actions()).isEmpty();
      assertThat(result.actors()).isEmpty();
    }
  }

  @Nested
  @DisplayName("SystemSettingsService.markPayOsWebhook / payOsLastWebhookAt")
  class PayOsWebhook {
    @Mock private SystemSettingRepository repository;
    @Mock private UserRepository users;
    @Mock private AuditService auditService;
    @Mock private NotificationService notifications;

    private final Map<String, SystemSetting> table = new HashMap<>();
    private SystemSettingsService service;

    @BeforeEach
    void setUp() {
      service =
          new SystemSettingsService(
              repository, users, auditService, notifications, Clock.fixed(NOW, ZoneOffset.UTC));
      lenient()
          .when(repository.findAllWithUpdater())
          .thenAnswer(call -> new ArrayList<>(table.values()));
      lenient()
          .when(repository.findById(anyString()))
          .thenAnswer(call -> Optional.ofNullable(table.get((String) call.getArgument(0))));
      lenient()
          .when(repository.save(any(SystemSetting.class)))
          .thenAnswer(
              call -> {
                SystemSetting setting = call.getArgument(0);
                setting.setUpdatedAt(NOW);
                table.put(setting.getKey(), setting);
                return setting;
              });
    }

    private void stored(String value) {
      SystemSetting setting = new SystemSetting();
      setting.setKey(KEY);
      setting.setValue(value);
      setting.setUpdatedAt(NOW);
      table.put(KEY, setting);
    }

    @Test
    @DisplayName("UTC036 No webhook received yet → payOsLastWebhookAt is null")
    void neverReceived() {
      assertThat(service.payOsLastWebhookAt()).isNull();
    }

    @Test
    @DisplayName("UTC037 markPayOsWebhook → time stored as ISO text and payOsLastWebhookAt returns the clock time")
    void marksNow() {
      service.markPayOsWebhook();

      assertThat(table.get(KEY).getValue()).isEqualTo(NOW.toString());
      assertThat(table.get(KEY).getUpdatedBy()).isNull();
      assertThat(service.payOsLastWebhookAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("UTC038 An older time is stored → markPayOsWebhook overwrites it (still one row)")
    void overwritesOld() {
      stored("2026-12-01T00:00:00Z");
      assertThat(service.payOsLastWebhookAt()).isEqualTo(Instant.parse("2026-12-01T00:00:00Z"));

      service.markPayOsWebhook();

      assertThat(table).hasSize(1);
      assertThat(service.payOsLastWebhookAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("UTC039 Stored value is not a valid time → null instead of an exception")
    void invalidStoredValue() {
      stored("not-a-time");

      assertThat(service.payOsLastWebhookAt()).isNull();
    }
  }
}
