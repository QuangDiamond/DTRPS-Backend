package com.dtrps.security;

import com.dtrps.modules.auth.repository.RefreshTokenRepository;
import com.dtrps.modules.auth.service.TokenService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Đảm bảo mỗi tài khoản ADMIN chỉ có duy nhất 1 phiên đang hoạt động: khi thiết bị mới đăng nhập,
 * phiên cũ bị thu hồi trong {@code refresh_tokens} và bị chặn ngay (401) ở mọi request tiếp theo
 * mà không phải đợi hết hạn 15 phút của access token.
 */
public class AdminSessionFilter extends OncePerRequestFilter {
  private static final String ROLE_ADMIN = "ROLE_ADMIN";
  private static final String SESSION_REPLACED_MESSAGE =
      "Tài khoản quản trị vừa được đăng nhập trên thiết bị khác.";

  private final RefreshTokenRepository refreshTokenRepository;
  private final ObjectMapper objectMapper;

  public AdminSessionFilter(
      RefreshTokenRepository refreshTokenRepository, ObjectMapper objectMapper) {
    this.refreshTokenRepository = refreshTokenRepository;
    this.objectMapper = objectMapper;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth instanceof JwtAuthenticationToken jwtAuth && hasAdminRole(jwtAuth)) {
      String sid = jwtAuth.getToken().getClaimAsString(TokenService.SESSION_ID_CLAIM);
      if (sid != null && !sid.isBlank()) {
        UUID familyId = parseUuid(sid);
        if (familyId == null || !refreshTokenRepository.existsByFamilyIdAndRevokedAtIsNull(familyId)) {
          SecurityContextHolder.clearContext();
          response.setStatus(HttpStatus.UNAUTHORIZED.value());
          response.setCharacterEncoding(StandardCharsets.UTF_8.name());
          response.setContentType(MediaType.APPLICATION_JSON_VALUE);
          objectMapper.writeValue(
              response.getWriter(),
              Map.of("message", SESSION_REPLACED_MESSAGE, "code", "SESSION_REPLACED"));
          return;
        }
      }
    }
    filterChain.doFilter(request, response);
  }

  private static boolean hasAdminRole(JwtAuthenticationToken auth) {
    return auth.getAuthorities().stream()
        .anyMatch(authority -> ROLE_ADMIN.equals(authority.getAuthority()));
  }

  private static UUID parseUuid(String value) {
    try {
      return UUID.fromString(value);
    } catch (IllegalArgumentException ex) {
      return null;
    }
  }
}
