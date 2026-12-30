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
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import javax.ws.rs.core.CacheControl;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.Response.Status;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import org.exoplatform.commons.api.settings.SettingService;
import org.exoplatform.commons.api.settings.SettingValue;
import org.exoplatform.commons.api.settings.data.Context;
import org.exoplatform.commons.api.settings.data.Scope;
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
import org.exoplatform.webconferencing.CallInfo;
import org.exoplatform.webconferencing.InvalidCallException;
import org.exoplatform.webconferencing.UploadFileInfo;
import org.exoplatform.webconferencing.UserInfo;
import org.exoplatform.webconferencing.WebConferencingService;
import org.exoplatform.webconferencing.client.ErrorInfo;
import org.exoplatform.webconferencing.dao.StorageException;
import org.exoplatform.webconferencing.jitsi.JitsiProvider;
import org.json.JSONArray;
import org.json.JSONObject;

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

  /** A guest id the token endpoint issues: the given id, a dash and a random UUID. */
  private static final Pattern     ISSUED_GUEST_ID_PATTERN = Pattern.compile(".+-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");

  private WebConferencingService   webconferencing;

  private JitsiProvider            provider;

  private UserHandler              userHandler;

  private JitsiContextResource     resource;

  private SettingService           settingService;

  /** The settings the resource keeps in the store, by setting name. */
  private final Map<String, String> settings = new LinkedHashMap<>();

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
    settingService = storeOfSettings();
    resource = new JitsiContextResource(webconferencing, null, null, organization, settingService);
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

  /**
   * A guest token is issued for the id the caller gave followed by a random
   * UUID, and the response returns that id: the token opens the context of
   * that id, not of the id the caller gave. Mutant: the id signed as given.
   *
   * @throws Exception never
   */
  @Test
  void aRequestWithoutSignedInUserGetsAGuestTokenForAnInvitationAndAnIdMadeFromTheOneItGave() throws Exception {
    when(webconferencing.checkInvite("call-1", "invite-1", IdentityConstants.ANONIM)).thenReturn(true);
    Response response = resource.token(requestWithToken(null), "call-1", "invite-1", "guest-ann-lee-1");
    assertEquals(Status.OK.getStatusCode(), response.getStatus());
    assertNoStore(response);
    Claims claims = parse(tokenOf(response));
    assertEquals("internal_auth", claims.get("action"));
    assertEquals("guest", claims.get("scope"));
    String issuedId = guestIdOf(response);
    assertTrue(ISSUED_GUEST_ID_PATTERN.matcher(issuedId).matches(), issuedId);
    assertTrue(issuedId.startsWith("guest-ann-lee-1-"), issuedId);
    assertEquals(issuedId, claims.get("gid"));
    long lifetime = claims.getExpiration().getTime() - System.currentTimeMillis();
    assertTrue(lifetime > 0 && lifetime <= TimeUnit.MINUTES.toMillis(10));
    assertTrue(resource.isContextAllowed(requestWithToken(tokenOf(response)), issuedId));
    assertFalse(resource.isContextAllowed(requestWithToken(tokenOf(response)), "guest-ann-lee-1"));
    assertFalse(resource.isContextAllowed(requestWithToken(tokenOf(response)), "guest-bob-kim-2"));
  }

  /**
   * Two tokens asked with one guest id are issued for two different ids, and
   * neither opens the context of the other's id. Mutant: the id signed as
   * given (one id for both tokens).
   *
   * @throws Exception never
   */
  @Test
  void twoTokensAskedWithOneGuestIdAreIssuedForTwoIdsAndNeitherOpensTheOthersContext() throws Exception {
    when(webconferencing.checkInvite("call-1", "invite-1", IdentityConstants.ANONIM)).thenReturn(true);
    Response first = resource.token(requestWithToken(null), "call-1", "invite-1", "guest-ann-lee-1");
    Response second = resource.token(requestWithToken(null), "call-1", "invite-1", "guest-ann-lee-1");
    String firstId = guestIdOf(first);
    String secondId = guestIdOf(second);
    assertFalse(firstId.equals(secondId), firstId);
    assertEquals(firstId, parse(tokenOf(first)).get("gid"));
    assertEquals(secondId, parse(tokenOf(second)).get("gid"));
    assertTrue(resource.isContextAllowed(requestWithToken(tokenOf(first)), firstId));
    assertTrue(resource.isContextAllowed(requestWithToken(tokenOf(second)), secondId));
    assertFalse(resource.isContextAllowed(requestWithToken(tokenOf(first)), secondId));
    assertFalse(resource.isContextAllowed(requestWithToken(tokenOf(second)), firstId));
  }

  /**
   * The issued id is returned as a JSON string whatever characters the given
   * id holds — a quote, a backslash, a closing script tag, control characters
   * — so the response stays valid JSON, with no raw control character, and the
   * caller reads back the exact id the token holds. Mutants: the id written
   * between quotes as is; only the quote and the backslash escaped.
   *
   * @throws Exception never
   */
  @Test
  void theIssuedGuestIdIsReturnedAsAJsonStringWhateverTheGivenIdHolds() throws Exception {
    when(webconferencing.checkInvite("call-1", "invite-1", IdentityConstants.ANONIM)).thenReturn(true);
    String givenId = "guest-ann \"o\\lee</script>\t\u0001\u001f-1";
    Response response = resource.token(requestWithToken(null), "call-1", "invite-1", givenId);
    assertEquals(Status.OK.getStatusCode(), response.getStatus());
    assertTrue(((String) response.getEntity()).chars().noneMatch(c -> c < 0x20), (String) response.getEntity());
    String issuedId = guestIdOf(response);
    assertTrue(issuedId.startsWith(givenId + "-"), issuedId);
    assertEquals(issuedId, parse(tokenOf(response)).get("gid"));
  }

  /**
   * A given id too long for a call participant id with the random part is cut
   * first: the issued id holds 255 characters, the start of the given id
   * followed by a dash and a UUID. A shorter id is kept whole. Mutant: the
   * given id never cut.
   *
   * @throws Exception never
   */
  @Test
  void aGivenIdTooLongForACallParticipantIdIsCutSoThatTheIssuedIdFits() throws Exception {
    when(webconferencing.checkInvite("call-1", "invite-1", IdentityConstants.ANONIM)).thenReturn(true);
    String longId = "guest-" + "a".repeat(294);
    String issuedId = guestIdOf(resource.token(requestWithToken(null), "call-1", "invite-1", longId));
    assertEquals(255, issuedId.length(), issuedId);
    assertTrue(issuedId.startsWith(longId.substring(0, 218) + "-"), issuedId);
    assertTrue(ISSUED_GUEST_ID_PATTERN.matcher(issuedId).matches(), issuedId);

    String fittingId = "guest-" + "b".repeat(212);
    String keptId = guestIdOf(resource.token(requestWithToken(null), "call-1", "invite-1", fittingId));
    assertEquals(255, keptId.length(), keptId);
    assertTrue(keptId.startsWith(fittingId + "-"), keptId);
  }

  /**
   * A given id cut where a character takes two UTF-16 units is cut before that
   * character, never between its two halves. Mutant: the surrogate check
   * removed.
   *
   * @throws Exception never
   */
  @Test
  void aGivenIdIsNeverCutInTheMiddleOfACharacter() throws Exception {
    when(webconferencing.checkInvite("call-1", "invite-1", IdentityConstants.ANONIM)).thenReturn(true);
    String start = "guest-" + "a".repeat(211);
    String longId = start + "😀" + "b".repeat(40);
    String issuedId = guestIdOf(resource.token(requestWithToken(null), "call-1", "invite-1", longId));
    assertEquals(254, issuedId.length(), issuedId);
    assertTrue(issuedId.startsWith(start + "-"), issuedId);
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
    assertFalse(json(response).has("guestId"));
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
    JitsiContextResource withoutProvider = new JitsiContextResource(webconferencing,
                                                                    null,
                                                                    null,
                                                                    mock(OrganizationService.class),
                                                                    settingService);
    signIn("john");
    Response response = withoutProvider.settings(requestWithToken(null));
    assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
    assertNoStore(response);
  }

  @Test
  void aUserOnACallGetsItsTokenWithTheRecordingOwnerReadFromTheCall() throws Exception {
    CallInfo call = privateCall("p_john-mary", "john", "mary");
    when(webconferencing.isOnCall(call, "mary")).thenReturn(true);
    when(webconferencing.isOnCallAsMember(call, "mary")).thenReturn(true);
    UserInfo mary = new UserInfo("mary", "Mary", "Smith");
    when(webconferencing.getUserInfo("mary")).thenReturn(mary);
    signIn("mary");
    Response response = resource.callToken(requestWithToken(null), "p_john-mary", "Mallory");
    assertEquals(Status.OK.getStatusCode(), response.getStatus());
    assertNoStore(response);
    Claims claims = parseExternal(json(response).getString("token"));
    assertEquals("call_access", claims.get("action"));
    assertEquals("p_john-mary", claims.get("callId"));
    assertEquals("Mary Smith", claims.get("name"));
    Claims recording = parseExternal(json(response).getString("recordingToken"));
    assertEquals("call_recording", recording.get("action"));
    assertEquals("p_john-mary", recording.get("callId"));
    assertEquals("john", recording.get("owner"));
    assertEquals("user", recording.get("type"));
    assertEquals("mary", recording.get("moderator"));
    assertEquals(Set.of("john", "mary"), Set.copyOf((List<?>) recording.get("participants")));
    for (Claims issued : List.of(claims, recording)) {
      long lifetime = issued.getExpiration().getTime() - System.currentTimeMillis();
      assertTrue(lifetime > 0 && lifetime <= TimeUnit.MINUTES.toMillis(10));
    }
  }

  /**
   * A platform user the call's invitation added is read back with the call as a
   * user: only the web conferencing service tells them from a member.
   *
   * @throws Exception never
   */
  @Test
  void aSignedInUserOnTheCallAsAGuestGetsNoRecordingToken() throws Exception {
    CallInfo call = privateCall("p_john-mary", "john", "ann");
    when(webconferencing.isOnCall(call, "ann")).thenReturn(true);
    when(webconferencing.isOnCallAsMember(call, "ann")).thenReturn(false);
    signIn("ann");
    Response response = resource.callToken(requestWithToken(null), "p_john-mary", null);
    assertEquals(Status.OK.getStatusCode(), response.getStatus());
    assertEquals("p_john-mary", parseExternal(json(response).getString("token")).get("callId"));
    assertFalse(json(response).has("recordingToken"));
  }

  /**
   * The token of a call travels in a request header, which servers limit to 8 KB
   * with the whole request head by default: its size does not follow the number
   * of participants.
   *
   * @throws Exception never
   */
  @Test
  void theTokenOfACallFitsInAHeaderWhateverTheNumberOfParticipants() throws Exception {
    CallInfo call = privateCall("g_all", "john", "mary");
    Set<UserInfo> members = IntStream.range(0, 2000)
                                     .mapToObj(i -> new UserInfo("member-number-" + i, "Member", "Number"))
                                     .collect(Collectors.toSet());
    when(call.getParticipants()).thenReturn(members);
    when(webconferencing.isOnCall(call, "john")).thenReturn(true);
    when(webconferencing.isOnCallAsMember(call, "john")).thenReturn(true);
    signIn("john");
    JSONObject response = json(resource.callToken(requestWithToken(null), "g_all", null));
    assertTrue(response.getString("token").length() < 1024, response.getString("token"));
    assertEquals(2000, parseExternal(response.getString("recordingToken")).get("participants", List.class).size());
  }

  @Test
  void aCallWhoseIdIsNotInLowerCaseGetsNoToken() throws Exception {
    CallInfo call = privateCall("p_john-Mary", "john", "mary");
    when(webconferencing.isOnCall(call, "john")).thenReturn(true);
    signIn("john");
    assertAccessDenied(resource.callToken(requestWithToken(null), "p_john-Mary", null));
  }

  @Test
  void aUserWhoIsNotOnACallGetsNoTokenOfIt() throws Exception {
    CallInfo call = privateCall("p_john-mary", "john", "mary");
    when(webconferencing.isOnCall(call, "mallory")).thenReturn(false);
    signIn("mallory");
    assertAccessDenied(resource.callToken(requestWithToken(null), "p_john-mary", null));
    assertAccessDenied(resource.callToken(requestWithToken(null), "p_unknown", null));
    assertAccessDenied(resource.callToken(requestWithToken(null), " ", null));
    assertAccessDenied(resource.callToken(requestWithToken(null), null, null));
  }

  @Test
  void aRequestWithoutSignedInUserGetsNoCallTokenWithoutTheTokenOfAGuest() throws Exception {
    CallInfo call = privateCall("p_john-mary", "john", "mary");
    when(webconferencing.isOnCall(eq(call), nullable(String.class))).thenReturn(true);
    assertAccessDenied(resource.callToken(requestWithToken(null), "p_john-mary", "Mallory"));
    assertAccessDenied(resource.callToken(requestWithToken(gatewayToken(INTERNAL_SECRET)), "p_john-mary", "Mallory"));
    assertAccessDenied(resource.callToken(requestWithToken(guestToken(EXTERNAL_SECRET, 10, "guest-ann-lee-1")), "p_john-mary", "Mallory"));
    assertAccessDenied(resource.callToken(requestWithToken(guestToken(INTERNAL_SECRET, -1, "guest-ann-lee-1")), "p_john-mary", "Mallory"));
    assertAccessDenied(resource.callToken(requestWithToken(guestToken(INTERNAL_SECRET, 10, null)), "p_john-mary", "Mallory"));
    signIn(IdentityConstants.ANONIM);
    assertAccessDenied(resource.callToken(requestWithToken(null), "p_john-mary", "Mallory"));
  }

  @Test
  void aGuestGetsTheTokenOfTheCallThatHoldsItMarkedAsAGuestAndWithoutARecordingOwner() throws Exception {
    CallInfo call = privateCall("p_john-mary", "john", "mary");
    CallInfo other = privateCall("p_bob-kim", "bob", "kim");
    when(webconferencing.isOnCall(call, "guest-ann-lee-1")).thenReturn(true);
    when(webconferencing.isOnCall(other, "guest-ann-lee-1")).thenReturn(false);
    HttpServletRequest request = requestWithToken(guestToken(INTERNAL_SECRET, 10, "guest-ann-lee-1"));
    Response response = resource.callToken(request, "p_john-mary", "Ann Lee");
    assertEquals(Status.OK.getStatusCode(), response.getStatus());
    Claims claims = parseExternal(json(response).getString("token"));
    assertEquals("p_john-mary", claims.get("callId"));
    assertEquals("Ann Lee (guest)", claims.get("name"));
    assertFalse(json(response).has("recordingToken"));
    assertEquals("(guest)", parseExternal(json(resource.callToken(request, "p_john-mary", null)).getString("token")).get("name"));
    assertAccessDenied(resource.callToken(request, "p_bob-kim", "Ann Lee"));
  }

  @Test
  void aCallTokenIsNotIssuedWhenTheCallCannotBeRead() throws Exception {
    when(webconferencing.getCall("p_john-mary")).thenThrow(new InvalidCallException("unavailable"));
    signIn("john");
    assertServerError(resource.callToken(requestWithToken(null), "p_john-mary", null));
  }

  /**
   * The upload link's token and the call token are signed with one secret: the
   * upload refuses any token issued for an action, whatever its other claims.
   *
   * @throws Exception never
   */
  @Test
  void theUploadAcceptsTheTokenOfAnUploadLinkOnly() throws Exception {
    HttpServletRequest request = requestWithToken(null);
    assertEquals(Status.BAD_REQUEST.getStatusCode(), resource.upload(request, uploadToken("call_access")).getStatus());
    assertEquals(Status.BAD_REQUEST.getStatusCode(), resource.upload(request, uploadToken("call_recording")).getStatus());
    assertEquals(Status.BAD_REQUEST.getStatusCode(), resource.upload(request, uploadToken("external_auth")).getStatus());
    verify(webconferencing, never()).uploadFile(any(), any());
    assertEquals(Status.OK.getStatusCode(), resource.upload(request, uploadToken(null)).getStatus());
    verify(webconferencing).uploadFile(any(), eq(request));
  }

  /**
   * The request holds the call id only: the owner, its type and the
   * participants are those of the stored call, the moderator is the signed-in
   * user. Mutants: the owner kept as the signed-in user; the participants kept
   * without the moderator.
   *
   * @throws Exception never
   */
  @Test
  void whoTheRecordingBelongsToIsKeptFromTheCallAndTheSignedInUser() throws Exception {
    memberCall("p_john-mary", "mary");
    signIn("mary");
    Response response = resource.saveRecordingOwner("p_john-mary");
    assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
    assertNoStore(response);
    assertEquals(1, settings.size());
    Map.Entry<String, String> setting = settings.entrySet().iterator().next();
    assertTrue(setting.getKey().length() <= 200, setting.getKey());
    JSONObject kept = new JSONObject(setting.getValue());
    assertEquals(Set.of("owner", "type", "moderator", "participants", "savedDate"), kept.keySet());
    assertEquals("john", kept.getString("owner"));
    assertEquals("user", kept.getString("type"));
    assertEquals("mary", kept.getString("moderator"));
    assertEquals(Set.of("john", "mary"), Set.copyOf(kept.getJSONArray("participants").toList()));
    assertTrue(Math.abs(System.currentTimeMillis() - kept.getLong("savedDate")) < TimeUnit.MINUTES.toMillis(1));
  }

  /**
   * One setting per call: the member who became the moderator last is kept.
   *
   * @throws Exception never
   */
  @Test
  void theLastMemberWhoBecameTheModeratorIsKept() throws Exception {
    CallInfo call = memberCall("p_john-mary", "john");
    when(webconferencing.isOnCallAsMember(call, "mary")).thenReturn(true);
    signIn("john");
    assertEquals(Status.NO_CONTENT.getStatusCode(), resource.saveRecordingOwner("p_john-mary").getStatus());
    signIn("mary");
    assertEquals(Status.NO_CONTENT.getStatusCode(), resource.saveRecordingOwner("p_john-mary").getStatus());
    assertEquals(1, settings.size());
    assertEquals("mary", new JSONObject(settings.values().iterator().next()).getString("moderator"));
  }

  /**
   * A call id holds up to 255 characters, a setting name fewer: each call is
   * kept under a name of its own that fits, and its upload finds it. Mutant: the
   * call id as the setting name.
   *
   * @throws Exception never
   */
  @Test
  void aCallWithTheLongestIdIsKeptAndUploaded() throws Exception {
    String callId = "g_" + "a".repeat(253);
    String otherId = "g_" + "a".repeat(252) + "b";
    memberCall(callId, "john");
    memberCall(otherId, "john");
    signIn("john");
    assertEquals(Status.NO_CONTENT.getStatusCode(), resource.saveRecordingOwner(callId).getStatus());
    assertEquals(Status.NO_CONTENT.getStatusCode(), resource.saveRecordingOwner(otherId).getStatus());
    assertEquals(2, settings.size());
    assertTrue(settings.keySet().stream().allMatch(name -> name.length() <= 200), settings.keySet().toString());
    assertEquals(Status.OK.getStatusCode(), resource.upload(requestWithToken(null), linkToken(callId)).getStatus());
  }

  @Test
  void nothingIsKeptForACallerWhoIsNotAMemberOfTheCall() throws Exception {
    CallInfo call = memberCall("p_john-mary", "john");
    when(webconferencing.isOnCall(call, "ann")).thenReturn(true);
    when(webconferencing.isOnCallAsMember(call, "ann")).thenReturn(false);
    when(webconferencing.isOnCallAsMember(any(), isNull())).thenReturn(true);
    // No user signed in, then an anonymous one
    assertRefused(Status.UNAUTHORIZED, ErrorInfo.CODE_ACCESS_ERROR, resource.saveRecordingOwner("p_john-mary"));
    signIn(IdentityConstants.ANONIM);
    assertRefused(Status.UNAUTHORIZED, ErrorInfo.CODE_ACCESS_ERROR, resource.saveRecordingOwner("p_john-mary"));
    // Not on the call: the same answer as for a call that does not exist
    signIn("mallory");
    assertCallNotFound(resource.saveRecordingOwner("p_john-mary"));
    // On the call as a guest only
    signIn("ann");
    assertAccessDenied(resource.saveRecordingOwner("p_john-mary"));
    // A call that does not exist
    signIn("john");
    when(webconferencing.isOnCallAsMember(nullable(CallInfo.class), eq("john"))).thenReturn(true);
    assertCallNotFound(resource.saveRecordingOwner("p_unknown"));
    // A call with no owner to keep, for one of its participants
    CallInfo callWithoutOwner = memberCall("p_john-ann", "john");
    when(callWithoutOwner.getOwner()).thenReturn(null);
    when(webconferencing.isOnCall(callWithoutOwner, "john")).thenReturn(true);
    assertCallNotFound(resource.saveRecordingOwner("p_john-ann"));
    // No call id
    assertRefused(Status.BAD_REQUEST, ErrorInfo.CODE_CLIENT_ERROR, resource.saveRecordingOwner(" "));
    assertRefused(Status.BAD_REQUEST, ErrorInfo.CODE_CLIENT_ERROR, resource.saveRecordingOwner(null));
    assertTrue(settings.isEmpty(), settings.toString());
    verify(settingService, never()).set(any(), any(), anyString(), any());
  }

  @Test
  void nothingIsKeptForACallWhoseIdIsNotInLowerCase() throws Exception {
    memberCall("p_john-Mary", "john");
    signIn("john");
    assertRefused(Status.BAD_REQUEST, ErrorInfo.CODE_CLIENT_ERROR, resource.saveRecordingOwner("p_john-Mary"));
    assertTrue(settings.isEmpty(), settings.toString());
  }

  @Test
  void nothingIsKeptWhenTheCallCannotBeRead() throws Exception {
    when(webconferencing.getCall("p_john-mary")).thenThrow(new InvalidCallException("unavailable"));
    signIn("john");
    assertServerError(resource.saveRecordingOwner("p_john-mary"));
    assertTrue(settings.isEmpty(), settings.toString());
  }

  @Test
  void theRequestFailsWhenWhoTheRecordingBelongsToCannotBeSaved() throws Exception {
    doThrow(new IllegalStateException("unavailable")).when(settingService).set(any(), any(), anyString(), any());
    memberCall("p_john-mary", "john");
    signIn("john");
    assertServerError(resource.saveRecordingOwner("p_john-mary"));
    assertTrue(settings.isEmpty(), settings.toString());
  }

  /**
   * A save removes what is saved more than 48 hours before, and keeps the rest.
   * Mutants: nothing removed; everything but the saved call removed; the newer
   * ones removed instead of the older.
   *
   * @throws Exception never
   */
  @Test
  void aSaveRemovesWhatWasKeptMoreThanTwoDaysAgo() throws Exception {
    settings.put("outdated", keptAt(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(49)));
    settings.put("recent", keptAt(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(47)));
    memberCall("p_john-mary", "john");
    signIn("john");
    assertEquals(Status.NO_CONTENT.getStatusCode(), resource.saveRecordingOwner("p_john-mary").getStatus());
    assertEquals(2, settings.size(), settings.toString());
    assertTrue(settings.containsKey("recent"));
    assertFalse(settings.containsKey("outdated"));
    verify(settingService, times(1)).getSettingsByContextAndScope(anyString(), anyString(), anyString(), anyString());
    verify(settingService, times(1)).remove(any(), any(), anyString());
  }

  @Test
  void whatIsSavedIsKeptWhenTheOutdatedOnesCannotBeRemoved() throws Exception {
    doThrow(new IllegalStateException("unavailable")).when(settingService)
                                                     .getSettingsByContextAndScope(anyString(), anyString(), anyString(), anyString());
    memberCall("p_john-mary", "john");
    signIn("john");
    assertEquals(Status.NO_CONTENT.getStatusCode(), resource.saveRecordingOwner("p_john-mary").getStatus());
    assertEquals(1, settings.size());
  }

  /**
   * The link's token holds the call id only: what the platform kept tells who
   * the recording belongs to, whatever else the token claims, the one-to-one
   * call being removed by then. It is read from the store, never from the cache
   * of a server. Mutants: the token's claims used; the cache read.
   *
   * @throws Exception never
   */
  @Test
  void theUploadOfALinkThatNamesTheCallOnlySavesTheRecordingForWhatIsKept() throws Exception {
    memberCall("p_john-mary", "mary");
    signIn("mary");
    assertEquals(Status.NO_CONTENT.getStatusCode(), resource.saveRecordingOwner("p_john-mary").getStatus());
    ConversationState.setCurrent(null);
    when(webconferencing.getCall("p_john-mary")).thenReturn(null);
    HttpServletRequest request = requestWithToken(null);
    String token = externalToken().claim("action", "recording_upload")
                                  .claim("callId", "p_john-mary")
                                  .claim("owner", "eve")
                                  .claim("type", "space")
                                  .claim("moderator", "eve")
                                  .claim("participants", List.of("eve"))
                                  .compact();
    assertEquals(Status.OK.getStatusCode(), resource.upload(request, token).getStatus());
    UploadFileInfo saved = uploadedInfo(request);
    assertEquals("p_john-mary", saved.getCallId());
    assertEquals("john", saved.getIdentity());
    assertEquals("user", saved.getType());
    assertEquals("mary", saved.getUser());
    assertEquals(Set.of("john", "mary"), Set.copyOf(saved.getParticipants()));
    verify(settingService, never()).get(any(), any(), anyString());
  }

  /**
   * Nothing kept, what was kept more than 24 hours before, or a token that names
   * no call: the upload is refused with one fixed text. Mutant: what is
   * outdated read as kept.
   *
   * @throws Exception never
   */
  @Test
  void theUploadIsRefusedWhenNothingIsKeptOfTheCall() throws Exception {
    HttpServletRequest request = requestWithToken(null);
    assertNothingKept(resource.upload(request, linkToken("p_john-mary")));
    memberCall("p_john-mary", "john");
    signIn("john");
    resource.saveRecordingOwner("p_john-mary");
    assertEquals(Status.OK.getStatusCode(), resource.upload(request, linkToken("p_john-mary")).getStatus());
    Response otherUse = resource.upload(request, uploadToken("call_access"));
    assertEquals("{\"error\":\"JWT token is invalid\"}", otherUse.getEntity());
    ageKept(TimeUnit.HOURS.toMillis(23));
    assertEquals(Status.OK.getStatusCode(), resource.upload(request, linkToken("p_john-mary")).getStatus());
    ageKept(TimeUnit.HOURS.toMillis(2));
    assertNothingKept(resource.upload(request, linkToken("p_john-mary")));
    assertNothingKept(resource.upload(request, externalToken().claim("action", "recording_upload").compact()));
    verify(webconferencing, times(2)).uploadFile(any(), any());
  }

  @Test
  void theUploadFailsWhenWhatIsKeptCannotBeRead() throws Exception {
    doThrow(new IllegalStateException("unavailable")).when(settingService).getFromStore(any(), any(), anyString());
    Response response = resource.upload(requestWithToken(null), linkToken("p_john-mary"));
    assertEquals(Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
    verify(webconferencing, never()).uploadFile(any(), any());
  }

  /**
   * A call app that keeps who the recording belongs to signs it in the link: the
   * upload takes it from the token, without reading what the platform kept.
   *
   * @throws Exception never
   */
  @Test
  void theUploadOfALinkThatHoldsWhoTheRecordingBelongsToReadsNothingKept() throws Exception {
    HttpServletRequest request = requestWithToken(null);
    assertEquals(Status.OK.getStatusCode(), resource.upload(request, uploadToken(null)).getStatus());
    UploadFileInfo saved = uploadedInfo(request);
    assertEquals("p_john-mary", saved.getCallId());
    assertEquals("john", saved.getIdentity());
    assertEquals("user", saved.getType());
    assertEquals("john", saved.getUser());
    assertEquals(List.of("john", "mary"), saved.getParticipants());
    verify(settingService, never()).getFromStore(any(), any(), anyString());
  }

  private CallInfo memberCall(String callId, String userId) throws Exception {
    CallInfo call = privateCall(callId, "john", "mary");
    when(webconferencing.isOnCallAsMember(call, userId)).thenReturn(true);
    return call;
  }

  private UploadFileInfo uploadedInfo(HttpServletRequest request) throws Exception {
    ArgumentCaptor<UploadFileInfo> captor = ArgumentCaptor.forClass(UploadFileInfo.class);
    verify(webconferencing).uploadFile(captor.capture(), eq(request));
    return captor.getValue();
  }

  private void assertNothingKept(Response response) throws Exception {
    assertEquals(Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    assertEquals("{\"error\":\"No owner is kept for the recording of this call\"}", response.getEntity());
  }

  private JwtBuilder externalToken() {
    return Jwts.builder().setSubject("exo-webconf").signWith(Keys.hmacShaKeyFor(EXTERNAL_SECRET.getBytes()));
  }

  private String linkToken(String callId) {
    return externalToken().claim("action", "recording_upload").claim("callId", callId).compact();
  }

  private static String keptAt(long savedDate) {
    return new JSONObject().put("owner", "john")
                           .put("type", "user")
                           .put("moderator", "john")
                           .put("participants", new JSONArray().put("john"))
                           .put("savedDate", savedDate)
                           .toString();
  }

  /** Makes every kept setting older by the given time. */
  private void ageKept(long milliseconds) {
    settings.replaceAll((name, value) -> {
      JSONObject kept = new JSONObject(value);
      return kept.put("savedDate", kept.getLong("savedDate") - milliseconds).toString();
    });
  }

  /**
   * A settings service of one server: it saves to the store and reads from it,
   * its own cache holding nothing that another server saved.
   */
  private SettingService storeOfSettings() {
    SettingService service = mock(SettingService.class);
    doAnswer(invocation -> {
      assertSettingsOf(invocation.getArgument(0), invocation.getArgument(1));
      SettingValue<?> value = invocation.getArgument(3);
      settings.put(invocation.getArgument(2), String.valueOf(value.getValue()));
      return null;
    }).when(service).set(any(), any(), anyString(), any());
    doAnswer(invocation -> {
      assertSettingsOf(invocation.getArgument(0), invocation.getArgument(1));
      String value = settings.get(invocation.<String> getArgument(2));
      return value == null ? null : SettingValue.create(value);
    }).when(service).getFromStore(any(), any(), anyString());
    doAnswer(invocation -> {
      assertSettingsOf(invocation.getArgument(0), invocation.getArgument(1));
      settings.remove(invocation.<String> getArgument(2));
      return null;
    }).when(service).remove(any(), any(), anyString());
    doAnswer(invocation -> {
      Map<String, SettingValue<String>> values = new HashMap<>();
      // The store finds the settings of a scope by the type and id of both
      if (List.of(Context.GLOBAL.getName(), Context.GLOBAL.getId(), "APPLICATION", "JitsiRecordingOwner")
              .equals(List.of(invocation.getArguments()))) {
        settings.forEach((name, value) -> values.put(name, SettingValue.create(value)));
      }
      return values;
    }).when(service).getSettingsByContextAndScope(anyString(), anyString(), anyString(), anyString());
    return service;
  }

  private static void assertSettingsOf(Context context, Scope scope) {
    assertEquals(Context.GLOBAL, context);
    assertEquals("APPLICATION", scope.getName());
    assertEquals("JitsiRecordingOwner", scope.getId());
  }

  private CallInfo privateCall(String callId, String ownerId, String otherId) throws Exception {
    UserInfo owner = new UserInfo(ownerId, ownerId, ownerId);
    CallInfo call = mock(CallInfo.class);
    when(call.getOwner()).thenReturn(owner);
    when(call.getParticipants()).thenReturn(Set.of(owner, new UserInfo(otherId, otherId, otherId)));
    when(webconferencing.getCall(callId)).thenReturn(call);
    return call;
  }

  private String uploadToken(String action) {
    return Jwts.builder()
               .setSubject("exo-webconf")
               .claim("action", action)
               .claim("callId", "p_john-mary")
               .claim("owner", "john")
               .claim("type", "user")
               .claim("moderator", "john")
               .claim("participants", List.of("john", "mary"))
               .signWith(Keys.hmacShaKeyFor(EXTERNAL_SECRET.getBytes()))
               .compact();
  }

  private Claims parseExternal(String token) {
    return Jwts.parser().setSigningKey(Keys.hmacShaKeyFor(EXTERNAL_SECRET.getBytes())).build().parseClaimsJws(token).getBody();
  }

  private void assertAccessDenied(Response response) {
    assertRefused(Status.FORBIDDEN, ErrorInfo.CODE_ACCESS_ERROR, response);
  }

  private void assertCallNotFound(Response response) {
    assertRefused(Status.NOT_FOUND, ErrorInfo.CODE_NOT_FOUND_ERROR, response);
  }

  private void assertRefused(Status status, String errorCode, Response response) {
    assertEquals(status.getStatusCode(), response.getStatus());
    assertNoStore(response);
    assertEquals(errorCode, ((ErrorInfo) response.getEntity()).getCode());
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

  /** The guest id a token response returns, read by org.json's default parser. */
  private String guestIdOf(Response response) {
    return json(response).getString("guestId");
  }

  /**
   * A token response's body, read by the default parser of org.json: it
   * accepts a single-quoted value and most raw control characters in a
   * string, which the call page's parser refuses. The test of the escaped id
   * checks the raw control characters separately.
   */
  private JSONObject json(Response response) {
    return new JSONObject((String) response.getEntity());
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
