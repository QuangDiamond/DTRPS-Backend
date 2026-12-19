package com.dtrps.modules.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.auth.dto.OtpTicketResponse;
import com.dtrps.modules.auth.dto.VerifyOtpRequest;
import com.dtrps.modules.auth.entity.EmailOtp;
import com.dtrps.modules.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

/**
 * Unit test AccountVerificationService.verifyRegisterCode / verifyResetCode — sheet Auth,
 * UTC058–UTC061 trong Report5.1.
 */
@ExtendWith(MockitoExtension.class)
class AccountVerificationVerifyTest {
  @Mock private OtpService otpService;
  @Mock private AuthService authService;
  @Mock private UserRepository users;

  private AccountVerificationService service;

  @BeforeEach
  void setUp() {
    service = new AccountVerificationService(otpService, authService, users);
  }

  @Test
  @DisplayName("UTC058 Correct register code, email with capitals/spaces → normalized email, ticket + 900 s returned")
  void verifyRegisterCode_valid() {
    when(otpService.verify("a@gmail.com", "123456", EmailOtp.REGISTER)).thenReturn("ticket-1");
    when(otpService.ticketSeconds()).thenReturn(900L);

    OtpTicketResponse response =
        service.verifyRegisterCode(new VerifyOtpRequest("  A@Gmail.com ", "123456"));

    assertThat(response.ticket()).isEqualTo("ticket-1");
    assertThat(response.expiresInSeconds()).isEqualTo(900L);
    verify(otpService).verify("a@gmail.com", "123456", EmailOtp.REGISTER);
  }

  @Test
  @DisplayName("UTC059 Wrong register code → ApiException from OtpService reaches the caller, no ticket")
  void verifyRegisterCode_wrongCode() {
    when(otpService.verify("a@gmail.com", "000000", EmailOtp.REGISTER))
        .thenThrow(new ApiException(HttpStatus.BAD_REQUEST, "Mã xác thực không đúng"));

    ApiException ex =
        catchThrowableOfType(
            ApiException.class,
            () -> service.verifyRegisterCode(new VerifyOtpRequest("a@gmail.com", "000000")));

    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  @DisplayName("UTC060 Correct reset code → ticket issued for purpose RESET_PASSWORD (not REGISTER)")
  void verifyResetCode_valid() {
    when(otpService.verify("a@gmail.com", "123456", EmailOtp.RESET_PASSWORD))
        .thenReturn("ticket-2");
    when(otpService.ticketSeconds()).thenReturn(900L);

    OtpTicketResponse response =
        service.verifyResetCode(new VerifyOtpRequest("a@gmail.com", "123456"));

    assertThat(response.ticket()).isEqualTo("ticket-2");
    assertThat(response.expiresInSeconds()).isEqualTo(900L);
  }

  @Test
  @DisplayName("UTC061 Reset code expired (more than 10 minutes) → 400 reaches the caller")
  void verifyResetCode_expired() {
    when(otpService.verify("a@gmail.com", "123456", EmailOtp.RESET_PASSWORD))
        .thenThrow(new ApiException(HttpStatus.BAD_REQUEST, "Mã xác thực đã hết hạn"));

    ApiException ex =
        catchThrowableOfType(
            ApiException.class,
            () -> service.verifyResetCode(new VerifyOtpRequest("a@gmail.com", "123456")));

    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
  }
}
