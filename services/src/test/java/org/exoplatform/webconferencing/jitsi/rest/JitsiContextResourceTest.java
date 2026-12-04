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
package org.exoplatform.webconferencing.jitsi.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.ws.rs.core.CacheControl;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.Response.Status;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import org.exoplatform.services.organization.OrganizationService;
import org.exoplatform.services.organization.User;
import org.exoplatform.services.organization.UserHandler;
import org.exoplatform.services.organization.UserStatus;
import org.exoplatform.services.security.ConversationState;
import org.exoplatform.services.security.Identity;
import org.exoplatform.services.security.IdentityConstants;
import org.exoplatform.webconferencing.CallState;
import org.exoplatform.webconferencing.ContextInfo;
import org.exoplatform.webconferencing.Utils;
import org.exoplatform.webconferencing.WebConferencingService;
import org.exoplatform.webconferencing.client.ErrorInfo;
import org.exoplatform.webconferencing.dao.StorageException;
import org.exoplatform.webconferencing.jitsi.JitsiProvider;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.HttpServletRequest;

class JitsiContextResourceTest {

  private static final String      INTERNAL_SECRET = "internal-secret-internal-secret-internal";

  private static final String      EXTERNAL_SECRET = "external-secret-external-secret-external";

  private static final String      AUTH_HEADER     = "X-Exoplatform-Auth";

  private static final Pattern     TOKEN_PATTERN   = Pattern.compile("\"token\": \" ([^\"]+)\"");

  private WebConferencingService   webconferencing;

  private JitsiProvider            provider;

  private UserHandler              userHandler;

  private JitsiContextResource     resource;

  @BeforeEach
  void setUp() throws Exception {
    webconferencing = mock(WebConferencingService.class);
    when(webconferencing.getUserCalls(anyString())).thenReturn(new CallState[0]);
    provider = mock(JitsiProvider.class);
    when(provider.getInternalAuthSecret()).thenReturn(INTERNAL_SECRET);
    when(provider.getExternalAuthSecret()).thenReturn(EXTERNAL_SECRET);
    when(webconferencing.getProvider(JitsiProvider.TYPE)).thenReturn(provider);
    OrganizationService organization = mock(OrganizationService.class);
    userHandler = mock(UserHandler.class);
    when(organization.getUserHandler()).thenReturn(userHandler);
    resource = new JitsiContextResource(webconferencing, null, null, organization);
    ConversationState.setCurrent(null);
  }

  @AfterEach
  void tearDown() {
    ConversationState.setCurrent(null);
  }

  @Test
  void aSignedInUserGetsTheirOwnContextOnly() {
    signIn("john");
    HttpServletRequest request = requestWithToken(null);
    assertTrue(resource.isContextAllowed(request, "john"));
    assertFalse(resource.isContextAllowed(request, "mary"));
    assertFalse(resource.isContextAllowed(request, "guest-ann-lee-1"));
  }

  @Test
  void anotherUsersContextIsRefusedWithForbiddenAndNotStored() {
    signIn("john");
    HttpServletRequest request = mock(HttpServletRequest.class);
    try (MockedStatic<Utils> utils = mockStatic(Utils.class)) {
      Response response = resource.context(request, "mary");
      assertEquals(Status.FORBIDDEN.getStatusCode(), response.getStatus());
      CacheControl cacheControl = (CacheControl) response.getMetadata().getFirst("Cache-Control");
      assertTrue(cacheControl.isNoStore());
      assertTrue(cacheControl.isNoCache());
      assertTrue(cacheControl.isPrivate());
      ErrorInfo error = (ErrorInfo) response.getEntity();
      assertEquals(ErrorInfo.CODE_ACCESS_ERROR, error.getCode());
      assertEquals("Access denied", error.getMessage());
      utils.verifyNoInteractions();
    }
  }

  @Test
  void theOwnContextIsReturnedAndNotStored() {
    signIn("john");
    HttpServletRequest request = mock(HttpServletRequest.class);
    ContextInfo context = mock(ContextInfo.class);
    try (MockedStatic<Utils> utils = mockStatic(Utils.class)) {
      utils.when(() -> Utils.getCurrentContext(eq("john"), any())).thenReturn(context);
      Response response = resource.context(request, "john");
      assertEquals(Status.OK.getStatusCode(), response.getStatus());
      assertEquals(context, response.getEntity());
      CacheControl cacheControl = (CacheControl) response.getMetadata().getFirst("Cache-Control");
      assertTrue(cacheControl.isNoStore());
      assertTrue(cacheControl.isNoCache());
      assertTrue(cacheControl.isPrivate());
    }
  }

  @Test
  void aRequestWithoutSignedInUserGetsTheContextOfItsOwnGuestOnly() throws Exception {
    when(userHandler.findUserByName("guest-john", UserStatus.ANY)).thenReturn(mock(User.class));
    HttpServletRequest request = requestWithToken(guestToken(INTERNAL_SECRET, 10, "guest-ann-lee-1"));
    assertTrue(resource.isContextAllowed(request, "guest-ann-lee-1"));
    assertFalse(resource.isContextAllowed(request, "guest-bob-kim-2"));
    assertFalse(resource.isContextAllowed(request, "john"));
    HttpServletRequest platformUserRequest = requestWithToken(guestToken(INTERNAL_SECRET, 10, "guest-john"));
    assertFalse(resource.isContextAllowed(platformUserRequest, "guest-john"));
  }

  @Test
  void anAnonymousStateIsTreatedAsNoSignedInUser() {
    signIn(IdentityConstants.ANONIM);
    HttpServletRequest request = requestWithToken(guestToken(INTERNAL_SECRET, 10, "guest-ann-lee-1"));
    assertTrue(resource.isContextAllowed(request, "guest-ann-lee-1"));
    assertFalse(resource.isContextAllowed(request, "john"));
  }

  @Test
  void aGuestContextIsRefusedWhenAGuestTokenHoldsNoGuestId() {
    assertFalse(resource.isContextAllowed(requestWithToken(guestToken(INTERNAL_SECRET, 10, null)), "guest-ann-lee-1"));
  }

  @Test
  void aGuestContextIsRefusedOnceACallHoldsTheGuest() throws Exception {
    when(webconferencing.getUserCalls("guest-ann-lee-1")).thenReturn(new CallState[] { new CallState("call-1", CallState.STARTED) });
    assertFalse(resource.isContextAllowed(requestWithToken(guestToken(INTERNAL_SECRET, 10, "guest-ann-lee-1")), "guest-ann-lee-1"));
  }

  @Test
  void aGuestContextIsRefusedWhenUsersCannotBeRead() throws Exception {
    when(userHandler.findUserByName("guest-ann-lee-1", UserStatus.ANY)).thenThrow(new IllegalStateException("unavailable"));
    assertFalse(resource.isContextAllowed(requestWithToken(guestToken(INTERNAL_SECRET, 10, "guest-ann-lee-1")), "guest-ann-lee-1"));
  }

  @Test
  void aGuestContextIsRefusedWhenCallsCannotBeRead() throws Exception {
    when(webconferencing.getUserCalls("guest-ann-lee-1")).thenThrow(new StorageException("unavailable"));
    assertFalse(resource.isContextAllowed(requestWithToken(guestToken(INTERNAL_SECRET, 10, "guest-ann-lee-1")), "guest-ann-lee-1"));
  }

  @Test
  void aGuestContextIsRefusedWithoutTheTokenIssuedForAnInvitation() {
    assertFalse(resource.isContextAllowed(requestWithToken(null), "guest-ann-lee-1"));
    assertFalse(resource.isContextAllowed(requestWithToken(gatewayToken(INTERNAL_SECRET)), "guest-ann-lee-1"));
    assertFalse(resource.isContextAllowed(requestWithToken(guestToken(EXTERNAL_SECRET, 10, "guest-ann-lee-1")), "guest-ann-lee-1"));
    assertFalse(resource.isContextAllowed(requestWithToken(guestToken(INTERNAL_SECRET, -1, "guest-ann-lee-1")), "guest-ann-lee-1"));
    assertFalse(resource.isContextAllowed(requestWithToken("not-a-token"), "guest-ann-lee-1"));
  }

  @Test
  void aRequestWithoutSignedInUserGetsNoTokenWithoutAnInvitationAndAGuestId() throws Exception {
    HttpServletRequest request = requestWithToken(null);
    assertAccessDenied(resource.token(request, null, null, null));
    assertAccessDenied(resource.token(request, "call-1", null, "guest-ann-lee-1"));
    assertAccessDenied(resource.token(request, null, "invite-1", "guest-ann-lee-1"));
    assertAccessDenied(resource.token(request, " ", "invite-1", "guest-ann-lee-1"));
    assertAccessDenied(resource.token(request, "call-1", "", "guest-ann-lee-1"));
    assertAccessDenied(resource.token(request, "call-1", "invite-1", null));
    assertAccessDenied(resource.token(request, "call-1", "invite-1", " "));
    verify(webconferencing, never()).checkInvite(anyString(), anyString(), anyString());
  }

  @Test
  void aRequestWithoutSignedInUserGetsNoTokenForAnInvitationTheCallDoesNotHold() throws Exception {
    when(webconferencing.checkInvite("call-1", "invite-1", IdentityConstants.ANONIM)).thenReturn(false);
    assertAccessDenied(resource.token(requestWithToken(null), "call-1", "invite-1", "guest-ann-lee-1"));
    signIn(IdentityConstants.ANONIM);
    assertAccessDenied(resource.token(requestWithToken(null), "call-1", "invite-1", "guest-ann-lee-1"));
  }

  @Test
  void aRequestWithoutSignedInUserGetsNoTokenForAnIdOfAnotherKind() throws Exception {
    when(webconferencing.checkInvite("call-1", "invite-1", IdentityConstants.ANONIM)).thenReturn(true);
    when(userHandler.findUserByName("guest-john", UserStatus.ANY)).thenReturn(mock(User.class));
    HttpServletRequest request = requestWithToken(null);
    assertAccessDenied(resource.token(request, "call-1", "invite-1", "john"));
    assertAccessDenied(resource.token(request, "call-1", "invite-1", "guest-john"));
  }

  @Test
  void aRequestWithoutSignedInUserGetsNoTokenForAGuestACallHolds() throws Exception {
    when(webconferencing.checkInvite("call-1", "invite-1", IdentityConstants.ANONIM)).thenReturn(true);
    when(webconferencing.getUserCalls("guest-ann-lee-1")).thenReturn(new CallState[] { new CallState("call-2", CallState.STARTED) });
    assertAccessDenied(resource.token(requestWithToken(null), "call-1", "invite-1", "guest-ann-lee-1"));
  }

  @Test
  void aTokenIsNotIssuedWhenThePlatformUsersCannotBeRead() throws Exception {
    when(webconferencing.checkInvite("call-1", "invite-1", IdentityConstants.ANONIM)).thenReturn(true);
    when(userHandler.findUserByName("guest-ann-lee-1", UserStatus.ANY)).thenThrow(new IllegalStateException("unavailable"));
    assertServerError(resource.token(requestWithToken(null), "call-1", "invite-1", "guest-ann-lee-1"));
  }

  @Test
  void aTokenIsNotIssuedWhenTheCallsCannotBeRead() throws Exception {
    when(webconferencing.checkInvite("call-1", "invite-1", IdentityConstants.ANONIM)).thenReturn(true);
    when(webconferencing.getUserCalls("guest-ann-lee-1")).thenThrow(new StorageException("unavailable"));
    assertServerError(resource.token(requestWithToken(null), "call-1", "invite-1", "guest-ann-lee-1"));
  }

  @Test
  void aRequestWithoutSignedInUserGetsAGuestTokenForAnInvitationAndTheGuestIdItTakes() throws Exception {
    when(webconferencing.checkInvite("call-1", "invite-1", IdentityConstants.ANONIM)).thenReturn(true);
    Response response = resource.token(requestWithToken(null), "call-1", "invite-1", "guest-ann-lee-1");
    assertEquals(Status.OK.getStatusCode(), response.getStatus());
    assertNoStore(response);
    Claims claims = parse(tokenOf(response));
    assertEquals("internal_auth", claims.get("action"));
    assertEquals("guest", claims.get("scope"));
    assertEquals("guest-ann-lee-1", claims.get("gid"));
    long lifetime = claims.getExpiration().getTime() - System.currentTimeMillis();
    assertTrue(lifetime > 0 && lifetime <= TimeUnit.MINUTES.toMillis(10));
    assertTrue(resource.isContextAllowed(requestWithToken(tokenOf(response)), "guest-ann-lee-1"));
    assertFalse(resource.isContextAllowed(requestWithToken(tokenOf(response)), "guest-bob-kim-2"));
  }

  @Test
  void aSignedInUserGetsTheTokenWithoutInvitationAndWithoutTheGuestScope() throws Exception {
    signIn("john");
    Response response = resource.token(requestWithToken(null), null, null, null);
    assertEquals(Status.OK.getStatusCode(), response.getStatus());
    assertNoStore(response);
    Claims claims = parse(tokenOf(response));
    assertEquals("internal_auth", claims.get("action"));
    assertNull(claims.get("scope"));
    assertNull(claims.get("gid"));
    verify(webconferencing, never()).checkInvite(anyString(), anyString(), anyString());
  }

  @Test
  void aTokenIsNotIssuedWhenTheInvitationCannotBeChecked() throws Exception {
    when(webconferencing.checkInvite("call-1", "invite-1", IdentityConstants.ANONIM)).thenThrow(new IllegalStateException("unavailable"));
    Response response = resource.token(requestWithToken(null), "call-1", "invite-1", "guest-ann-lee-1");
    assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
    assertNoStore(response);
    assertEquals(ErrorInfo.CODE_SERVER_ERROR, ((ErrorInfo) response.getEntity()).getCode());
  }

  @Test
  void theSettingsAreRefusedToARequestWithoutSignedInUserAndWithoutTheTokenIssuedForAnInvitation() {
    assertAccessDenied(resource.settings(requestWithToken(null)));
    assertAccessDenied(resource.settings(requestWithToken(gatewayToken(INTERNAL_SECRET))));
    assertAccessDenied(resource.settings(requestWithToken(guestToken(EXTERNAL_SECRET, 10, "guest-ann-lee-1"))));
    assertAccessDenied(resource.settings(requestWithToken(guestToken(INTERNAL_SECRET, -1, "guest-ann-lee-1"))));
    signIn(IdentityConstants.ANONIM);
    assertAccessDenied(resource.settings(requestWithToken(gatewayToken(INTERNAL_SECRET))));
    verify(provider, never()).getSettings();
  }

  @Test
  void theSettingsAreReturnedToAGuestWithTheTokenIssuedForAnInvitationAndToASignedInUser() {
    JitsiProvider.JitsiSettings settings = mock(JitsiProvider.JitsiSettings.class);
    when(provider.getSettings()).thenReturn(settings);
    Response guest = resource.settings(requestWithToken(guestToken(INTERNAL_SECRET, 10, "guest-ann-lee-1")));
    assertEquals(Status.OK.getStatusCode(), guest.getStatus());
    assertEquals(settings, guest.getEntity());
    assertNoStore(guest);
    signIn("john");
    Response user = resource.settings(requestWithToken(null));
    assertEquals(Status.OK.getStatusCode(), user.getStatus());
    assertEquals(settings, user.getEntity());
    assertNoStore(user);
  }

  @Test
  void aTokenOfTheExternalActionIsNotAGuestTokenWhateverItsScope() {
    HttpServletRequest request = requestWithToken(guestTokenOfAction("external_auth", INTERNAL_SECRET, "guest-ann-lee-1"));
    assertFalse(resource.isContextAllowed(request, "guest-ann-lee-1"));
    assertAccessDenied(resource.settings(request));
    verify(provider, never()).getSettings();
  }

  @Test
  void theSettingsErrorWhenTheProviderIsNotRegisteredIsNotStored() {
    when(webconferencing.getProvider(JitsiProvider.TYPE)).thenReturn(null);
    JitsiContextResource withoutProvider = new JitsiContextResource(webconferencing, null, null, mock(OrganizationService.class));
    signIn("john");
    Response response = withoutProvider.settings(requestWithToken(null));
    assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
    assertNoStore(response);
  }

  private void assertAccessDenied(Response response) {
    assertEquals(Status.FORBIDDEN.getStatusCode(), response.getStatus());
    assertNoStore(response);
    assertEquals(ErrorInfo.CODE_ACCESS_ERROR, ((ErrorInfo) response.getEntity()).getCode());
  }

  private void assertServerError(Response response) {
    assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
    assertNoStore(response);
    assertEquals(ErrorInfo.CODE_SERVER_ERROR, ((ErrorInfo) response.getEntity()).getCode());
  }

  private void assertNoStore(Response response) {
    CacheControl cacheControl = (CacheControl) response.getMetadata().getFirst("Cache-Control");
    assertNotNull(cacheControl, "the response carries no Cache-Control");
    assertTrue(cacheControl.isNoStore());
    assertTrue(cacheControl.isNoCache());
    assertTrue(cacheControl.isPrivate());
  }

  private String tokenOf(Response response) {
    Matcher matcher = TOKEN_PATTERN.matcher((String) response.getEntity());
    assertTrue(matcher.find());
    return matcher.group(1);
  }

  private Claims parse(String token) {
    return Jwts.parser().setSigningKey(Keys.hmacShaKeyFor(INTERNAL_SECRET.getBytes())).build().parseClaimsJws(token).getBody();
  }

  private HttpServletRequest requestWithToken(String token) {
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getHeader(AUTH_HEADER)).thenReturn(token);
    return request;
  }

  /** The token the issuing endpoint gives a guest, signed with the given secret. */
  private String guestToken(String secret, int minutesToLive, String guestId) {
    JwtBuilder builder = Jwts.builder()
                             .setSubject("exo-webconf")
                             .claim("action", "internal_auth")
                             .claim("scope", "guest")
                             .setExpiration(new Date(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(minutesToLive)));
    if (guestId != null) {
      builder.claim("gid", guestId);
    }
    return builder.signWith(Keys.hmacShaKeyFor(secret.getBytes())).compact();
  }

  /** A token of the guest scope for a guest id with the given action, signed with the given secret. */
  private String guestTokenOfAction(String action, String secret, String guestId) {
    return Jwts.builder()
               .setSubject("exo-webconf")
               .claim("action", action)
               .claim("scope", "guest")
               .claim("gid", guestId)
               .setExpiration(new Date(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10)))
               .signWith(Keys.hmacShaKeyFor(secret.getBytes()))
               .compact();
  }

  /** The token the gateway signs for the requests it forwards: no expiry and no scope. */
  private String gatewayToken(String secret) {
    return Jwts.builder()
               .setSubject("exo-webconf")
               .claim("action", "internal_auth")
               .signWith(Keys.hmacShaKeyFor(secret.getBytes()))
               .compact();
  }

  private void signIn(String userId) {
    ConversationState.setCurrent(new ConversationState(new Identity(userId)));
  }
}
