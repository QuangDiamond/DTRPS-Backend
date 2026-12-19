package com.dtrps.modules.auth.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.dtrps.modules.auth.config.OtpProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Unit test OtpService.ticketSeconds — sheet Auth, UTC062 trong Report5.1. */
@ExtendWith(MockitoExtension.class)
class OtpServiceTicketSecondsTest {
  @Mock private com.dtrps.modules.auth.repository.EmailOtpRepository otps;
  @Mock private OtpMailer mailer;

  @Test
  @DisplayName("UTC062 Ticket lifetime 15 minutes in the config → 900 seconds returned to the client")
  void ticketSeconds_fromConfig() {
    OtpProperties properties =
        new OtpProperties(
            Duration.ofMinutes(10),
            Duration.ofSeconds(60),
            5,
            Duration.ofMinutes(15),
            "SmartTravel");
    OtpService service =
        new OtpService(
            otps, mailer, properties, Clock.fixed(Instant.parse("2026-11-19T03:00:00Z"), ZoneOffset.UTC));

    assertThat(service.ticketSeconds()).isEqualTo(900L);
  }
}
