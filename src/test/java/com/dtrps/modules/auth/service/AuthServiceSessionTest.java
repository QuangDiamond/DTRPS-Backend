package com.dtrps.modules.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dtrps.exception.ApiException;
import com.dtrps.modules.admin.service.AuditService;
import com.dtrps.modules.auth.dto.AuthResponse;
import com.dtrps.modules.auth.dto.ChangePasswordRequest;
import com.dtrps.modules.auth.dto.RotatedSession;
import com.dtrps.modules.auth.dto.TokenPair;
import com.dtrps.modules.user.entity.Role;
import com.dtrps.modules.user.entity.User;
import com.dtrps.modules.user.repository.UserRepository;
import com.dtrps.modules.user.service.UserService;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Unit test AuthService.changePassword / logout / refresh — sheet Auth, UTC049–UTC057 trong
 * Report5.1.
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceSessionTest {
  private static final Long USER_ID = 7L;
  private static final String EMAIL = "a@gmail.com";
  private static final String OLD_PASSWORD = "OldPass@123";
  private static final String NEW_PASSWORD = "NewPass@456";

  @Mock private UserRepository users;
  @Mock private UserService userService;
  @Mock private TokenService tokenService;
  @Mock private LoginThrottle loginThrottle;
  @Mock private AuditService auditService;
  @Mock private PasswordEncoder passwordEncoder;

  private AuthService service;
  private User user;

  @BeforeEach
  void setUp() {
    lenient()
        .when(passwordEncoder.encode(anyString()))
        .thenAnswer(call -> "hash:" + call.getArgument(0));
    service =
        new AuthService(
            users, userService, tokenService, loginThrottle, auditService, passwordEncoder);
    user = new User();
    user.setUserId(USER_ID);
    user.setEmail(EMAIL);
    user.setFullName("Nam");
    user.setStatus("ACTIVE");
    user.setPasswordHash("old-hash");
    Role role = new Role();
    role.setRoleName("TRAVELLER");
    user.getRoles().add(role);
    lenient().when(users.findById(USER_ID)).thenReturn(Optional.of(user));
    lenient().when(passwordEncoder.matches(OLD_PASSWORD, "old-hash")).thenReturn(true);
    lenient()
        .when(tokenService.issue(any(User.class)))
        .thenReturn(new TokenPair("new-access", "new-refresh", 900));
  }

  @Test
  @DisplayName("UTC049 Correct current password → hash replaced, old sessions revoked, new session issued")
  void changePassword_valid() {
    AuthResponse response =
        service.changePassword(USER_ID, new ChangePasswordRequest(OLD_PASSWORD, NEW_PASSWORD));

    assertThat(user.getPasswordHash()).isEqualTo("hash:" + NEW_PASSWORD);
    verify(tokenService).revokeAll(USER_ID);
    verify(loginThrottle).reset(EMAIL);
    verify(auditService).record(USER_ID, "PASSWORD_CHANGED", "User", USER_ID);
    assertThat(response.accessToken()).isEqualTo("new-access");
    assertThat(response.refreshToken()).isEqualTo("new-refresh");
  }

  @Test
  @DisplayName("UTC050 Wrong current password → 400, failure counted, password unchanged")
  void changePassword_wrongCurrentPassword() {
    ApiException ex =
        catchThrowableOfType(
            ApiException.class,
            () ->
                service.changePassword(
                    USER_ID, new ChangePasswordRequest("Wrong@123", NEW_PASSWORD)));

    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(user.getPasswordHash()).isEqualTo("old-hash");
    verify(loginThrottle).recordFailure(EMAIL);
    verify(tokenService, never()).revokeAll(USER_ID);
  }

  @Test
  @DisplayName("UTC051 Account already locked by failed attempts → 429, password not even checked")
  void changePassword_blockedByThrottle() {
    when(loginThrottle.isBlocked(EMAIL)).thenReturn(true);

    ApiException ex =
        catchThrowableOfType(
            ApiException.class,
            () ->
                service.changePassword(
                    USER_ID, new ChangePasswordRequest(OLD_PASSWORD, NEW_PASSWORD)));

    assertThat(ex.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    verify(passwordEncoder, never()).matches(anyString(), anyString());
  }

  @Test
  @DisplayName("UTC052 User id of a deleted account → 401")
  void changePassword_userNotFound() {
    when(users.findById(99L)).thenReturn(Optional.empty());

    ApiException ex =
        catchThrowableOfType(
            ApiException.class,
            () ->
                service.changePassword(
                    99L, new ChangePasswordRequest(OLD_PASSWORD, NEW_PASSWORD)));

    assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  @DisplayName("UTC053 New password longer than 72 bytes (bcrypt limit) → 400, nothing changed")
  void changePassword_newPasswordTooLongForBcrypt() {
    String tooLong = "Aa1" + "x".repeat(70);

    ApiException ex =
        catchThrowableOfType(
            ApiException.class,
            () ->
                service.changePassword(USER_ID, new ChangePasswordRequest(OLD_PASSWORD, tooLong)));

    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(user.getPasswordHash()).isEqualTo("old-hash");
  }

  @Test
  @DisplayName("UTC054 New password of exactly 72 bytes → accepted (boundary)")
  void changePassword_newPasswordExactly72Bytes() {
    String boundary = "Aa1" + "x".repeat(69);

    service.changePassword(USER_ID, new ChangePasswordRequest(OLD_PASSWORD, boundary));

    assertThat(user.getPasswordHash()).isEqualTo("hash:" + boundary);
  }

  @Test
  @DisplayName("UTC055 Logout → every refresh token of the user is revoked")
  void logout_revokesAllSessions() {
    service.logout(USER_ID);

    verify(tokenService).revokeAll(USER_ID);
  }

  @Test
  @DisplayName("UTC056 Valid refresh token → new access and refresh token returned with the user")
  void refresh_valid() {
    when(tokenService.rotate("old-refresh"))
        .thenReturn(new RotatedSession(user, new TokenPair("a2", "r2", 900)));

    AuthResponse response = service.refresh("old-refresh");

    assertThat(response.accessToken()).isEqualTo("a2");
    assertThat(response.refreshToken()).isEqualTo("r2");
    assertThat(response.user().email()).isEqualTo(EMAIL);
  }

  @Test
  @DisplayName("UTC057 Refresh token rejected by TokenService (expired/reused) → same 401 reaches the caller")
  void refresh_rejected() {
    when(tokenService.rotate("bad"))
        .thenThrow(new ApiException(HttpStatus.UNAUTHORIZED, "Phiên đăng nhập đã hết hạn"));

    ApiException ex =
        catchThrowableOfType(ApiException.class, () -> service.refresh("bad"));

    assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
  }
}
