/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <gnu.org/licenses>.
 */
package org.exoplatform.webconferencing.jitsi.rest.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.ws.rs.core.Response;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.exoplatform.services.organization.OrganizationService;
import org.exoplatform.services.security.ConversationState;
import org.exoplatform.services.security.Identity;
import org.exoplatform.webconferencing.UserInfo;
import org.exoplatform.webconferencing.WebConferencingService;
import org.exoplatform.webconferencing.jitsi.JitsiProvider;
import org.exoplatform.webconferencing.jitsi.rest.JitsiContextResource;

import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The service token and the kind of authentication a request carries stay with
 * that request, whatever other requests are in progress at the same time.
 */
class WebconferencingSessionFilterTest {

  private static final String           INTERNAL_SECRET   = "internal-secret-internal-secret-internal";

  private static final String           EXTERNAL_SECRET   = "external-secret-external-secret-external";

  private static final String           AUTH_HEADER       = "X-Exoplatform-Auth";

  private final Map<String, Object>     contextAttributes = new HashMap<>();

  private ServletContext                servletContext;

  private WebconferencingSessionFilter  filter;

  private JitsiContextResource          resource;

  private WebConferencingService        webconferencing;

  private JitsiProvider                 provider;

  @BeforeEach
  void setUp() throws Exception {
    webconferencing = mock(WebConferencingService.class);
    provider = mock(JitsiProvider.class);
    when(provider.getInternalAuthSecret()).thenReturn(INTERNAL_SECRET);
    when(provider.getExternalAuthSecret()).thenReturn(EXTERNAL_SECRET);
    when(webconferencing.getProvider(JitsiProvider.TYPE)).thenReturn(provider);
    when(webconferencing.getUserInfo("john")).thenReturn(mock(UserInfo.class));
    filter = new WebconferencingSessionFilter();
    Field field = WebconferencingSessionFilter.class.getDeclaredField("webconferencing");
    field.setAccessible(true);
    field.set(filter, webconferencing);
    resource = new JitsiContextResource(webconferencing, null, null, mock(OrganizationService.class));
    servletContext = mock(ServletContext.class);
    doAnswer(invocation -> contextAttributes.put(invocation.getArgument(0), invocation.getArgument(1)))
        .when(servletContext)
        .setAttribute(anyString(), any());
    when(servletContext.getAttribute(anyString())).thenAnswer(invocation -> contextAttributes.get(invocation.getArgument(0)));
    ConversationState.setCurrent(new ConversationState(new Identity("john")));
  }

  @AfterEach
  void tearDown() {
    ConversationState.setCurrent(null);
  }

  @Test
  void theUserInfoResponseHoldsTheServiceTokenOfItsOwnRequestWhateverOtherRequestIsInProgress() throws Exception {
    String ownToken = serviceToken("internal_auth", INTERNAL_SECRET, null);
    String otherToken = serviceToken("internal_auth", INTERNAL_SECRET, "guest-ann-lee-1");
    HttpServletRequest own = request(ownToken);
    HttpServletRequest other = request(otherToken);
    assertTrue(filter.checkAuthToken(own));
    assertTrue(filter.checkAuthToken(other));

    Response response = resource.userInfo(own);

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertEquals(ownToken, ((JitsiContextResource.UserInfoResponse) response.getEntity()).getAuthToken());
    assertNull(contextAttributes.get("token"));
  }

  @Test
  void theKindOfAuthenticationStaysWithTheRequestThatPresentedIt() {
    HttpServletRequest internal = request(serviceToken("internal_auth", INTERNAL_SECRET, null));
    HttpServletRequest external = request(serviceToken("external_auth", EXTERNAL_SECRET, null));
    assertTrue(filter.checkAuthToken(internal));
    assertTrue(filter.checkAuthToken(external));

    assertEquals("internal_auth", internal.getAttribute("auth_type"));
    assertEquals("external_auth", external.getAttribute("auth_type"));
    assertNull(contextAttributes.get("auth_type"));
  }

  @Test
  void aTokenIsNotAcceptedWhenTheConnectorIsNotRegistered() {
    when(webconferencing.getProvider(JitsiProvider.TYPE)).thenReturn(null);
    assertFalse(filter.checkAuthToken(request(serviceToken("internal_auth", INTERNAL_SECRET, null))));
  }

  @Test
  void aTokenOfTheInternalSecretIsNotAcceptedWithoutThatSecret() {
    when(provider.getInternalAuthSecret()).thenReturn(null);
    assertFalse(filter.checkAuthToken(request(serviceToken("internal_auth", INTERNAL_SECRET, null))));
    assertTrue(filter.checkAuthToken(request(serviceToken("external_auth", EXTERNAL_SECRET, null))));
  }

  @Test
  void aSessionCookieIsNoValidSessionWhenThereIsNoSecretKey() throws Exception {
    ConversationState.setCurrent(null);
    HttpServletRequest request = request(serviceToken("internal_auth", INTERNAL_SECRET, null));
    when(request.getRequestURI()).thenReturn("/portal/rest/jitsi/userinfo");
    String sessionToken = Jwts.builder()
                              .claim("username", "john")
                              .signWith(Keys.hmacShaKeyFor(INTERNAL_SECRET.getBytes()))
                              .compact();
    when(request.getCookies()).thenReturn(new Cookie[] { new Cookie(WebConferencingService.SESSION_TOKEN_COOKIE, sessionToken) });
    HttpServletResponse response = mock(HttpServletResponse.class);
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    verify(chain).doFilter(request, response);
    assertNull(ConversationState.getCurrent());
  }

  @Test
  void theSecretKeyIsNotReadForARequestWithoutTheSessionCookie() throws Exception {
    HttpServletRequest request = request(serviceToken("internal_auth", INTERNAL_SECRET, null));
    when(request.getRequestURI()).thenReturn("/portal/rest/jitsi/userinfo");
    HttpServletResponse response = mock(HttpServletResponse.class);
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    verify(chain).doFilter(request, response);
    verify(webconferencing, never()).getSecretKey();
  }

  /** A request whose attributes are its own, in the context all the requests share. */
  private HttpServletRequest request(String token) {
    Map<String, Object> attributes = new HashMap<>();
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getHeader(AUTH_HEADER)).thenReturn(token);
    when(request.getServletContext()).thenReturn(servletContext);
    doAnswer(invocation -> attributes.put(invocation.getArgument(0), invocation.getArgument(1)))
        .when(request)
        .setAttribute(anyString(), any());
    when(request.getAttribute(anyString())).thenAnswer(invocation -> attributes.get(invocation.getArgument(0)));
    return request;
  }

  private String serviceToken(String action, String secret, String guestId) {
    JwtBuilder builder = Jwts.builder().setSubject("exo-webconf").claim("action", action);
    if (guestId != null) {
      builder.claim("scope", "guest")
             .claim("gid", guestId)
             .setExpiration(new Date(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10)));
    }
    return builder.signWith(Keys.hmacShaKeyFor(secret.getBytes())).compact();
  }
}
