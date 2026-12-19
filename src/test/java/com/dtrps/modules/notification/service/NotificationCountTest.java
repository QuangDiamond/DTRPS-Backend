package com.dtrps.modules.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dtrps.modules.notification.dto.LiveEvent;
import com.dtrps.modules.notification.dto.Notice;
import com.dtrps.modules.user.repository.NotificationRepository;
import com.dtrps.modules.user.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Unit test NotificationService.unreadCount (UTC019–UTC020), refreshUser (UTC021–UTC022) — sheet
 * Notification trong Report5.1.
 */
@ExtendWith(MockitoExtension.class)
class NotificationCountTest {
  private static final Instant NOW = Instant.parse("2026-12-19T03:00:00Z");
  private static final Long USER_ID = 7L;
  private static final Notice NOTICE =
      new Notice("REVIEW_HIDDEN", "Đánh giá đã bị ẩn", "Lý do: spam", "/explore/1", Map.of());

  @Mock private NotificationRepository notifications;
  @Mock private UserRepository users;
  @Mock private LiveEventHub hub;

  private NotificationService service() {
    return new NotificationService(notifications, users, hub, Clock.fixed(NOW, ZoneOffset.UTC));
  }

  @AfterEach
  void endTransaction() {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.clearSynchronization();
    }
  }

  @Test
  @DisplayName("UTC019 User has 5 unread notifications → count 5")
  void unreadCount() {
    when(notifications.countByUserUserIdAndIsReadFalse(USER_ID)).thenReturn(5L);

    assertThat(service().unreadCount(USER_ID)).isEqualTo(5L);
  }

  @Test
  @DisplayName("UTC020 Everything read → count 0")
  void allRead() {
    when(notifications.countByUserUserIdAndIsReadFalse(USER_ID)).thenReturn(0L);

    assertThat(service().unreadCount(USER_ID)).isZero();
  }

  @Test
  @DisplayName("UTC021 refreshUser outside a transaction → silent event (no notification id) pushed at once, nothing saved")
  void refreshNow() {
    service().refreshUser(USER_ID, NOTICE);

    ArgumentCaptor<LiveEvent> event = ArgumentCaptor.forClass(LiveEvent.class);
    verify(hub).sendToUser(eq(USER_ID), event.capture());
    assertThat(event.getValue().notificationId()).isNull();
    assertThat(event.getValue().type()).isEqualTo("REVIEW_HIDDEN");
    verifyNoInteractions(notifications);
  }

  @Test
  @DisplayName("UTC022 refreshUser inside a transaction → pushed only after commit, never on rollback")
  void refreshWaitsForCommit() {
    TransactionSynchronizationManager.initSynchronization();

    service().refreshUser(USER_ID, NOTICE);
    verify(hub, never()).sendToUser(any(), any());

    TransactionSynchronizationManager.getSynchronizations()
        .forEach(TransactionSynchronization::afterCommit);
    TransactionSynchronizationManager.clearSynchronization();

    verify(hub).sendToUser(eq(USER_ID), any(LiveEvent.class));
  }
}
