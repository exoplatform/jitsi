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
package org.exoplatform.webconferencing.jitsi.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import org.exoplatform.webconferencing.jitsi.util.GatewayPaths.Action;

/**
 * The gateway signs with the internal secret the three requests the call page
 * sends to the portal through it, and no other.
 */
class GatewayPathsTest {

  @Test
  void theRequestsTheCallPageSendsThroughTheGatewayAreSigned() {
    assertTrue(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/userinfo"));
    assertTrue(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/token"));
    assertTrue(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/resources/version"));
  }

  @Test
  void anyOtherPortalRequestIsNotSigned() {
    assertFalse(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/settings"));
    assertFalse(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/context/guest-ann-lee-1"));
    assertFalse(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/upload"));
    assertFalse(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/connectorsettings"));
    assertFalse(GatewayPaths.isCallPageService("/jitsi/portal/rest/v1/social/users"));
  }

  @Test
  void aPathSpelledAnotherWayIsNotSigned() {
    assertFalse(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/token/"));
    assertFalse(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/token;a=b"));
    assertFalse(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/Token"));
    assertFalse(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/token/../settings"));
    assertFalse(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/settings/../token"));
    assertFalse(GatewayPaths.isCallPageService("/jitsi/portal/rest/jitsi/resources/version/x"));
    assertFalse(GatewayPaths.isCallPageService("/portal/rest/jitsi/token"));
    assertFalse(GatewayPaths.isCallPageService(""));
    assertFalse(GatewayPaths.isCallPageService(null));
  }

  @Test
  void theRequestsTheCallPageSendsThroughTheGatewayAreSignedWithTheInternalSecret() {
    assertEquals(Action.INTERNAL_AUTH, GatewayPaths.actionFor("/jitsi/portal/rest/jitsi/userinfo"));
    assertEquals(Action.INTERNAL_AUTH, GatewayPaths.actionFor("/jitsi/portal/rest/jitsi/token"));
    assertEquals(Action.INTERNAL_AUTH, GatewayPaths.actionFor("/jitsi/portal/rest/jitsi/resources/version"));
  }

  @Test
  void anyOtherPortalRequestIsForwardedWithTheCallersCookiesAndNoServiceToken() {
    assertEquals(Action.NO_AUTH, GatewayPaths.actionFor("/jitsi/portal/rest/jitsi/settings"));
    assertEquals(Action.NO_AUTH, GatewayPaths.actionFor("/jitsi/portal/rest/jitsi/context/guest-ann-lee-1"));
    assertEquals(Action.NO_AUTH, GatewayPaths.actionFor("/jitsi/portal/rest/jitsi/upload"));
    assertEquals(Action.NO_AUTH, GatewayPaths.actionFor("/jitsi/portal/rest/jitsi/token/"));
    assertEquals(Action.NO_AUTH, GatewayPaths.actionFor("/jitsi/portal/rest/jitsi/token/../settings"));
  }

  @Test
  void aRequestForTheJitsiServerIsForwardedWithTheTokenOfTheCallerOnly() {
    assertEquals(Action.CALLER_AUTH, GatewayPaths.actionFor("/jitsi/api/v1/calls/p_john-mary/token"));
    assertEquals(Action.CALLER_AUTH, GatewayPaths.actionFor("/jitsi/api/v1/calls/p_john-mary"));
    assertEquals(Action.CALLER_AUTH, GatewayPaths.actionFor("/jitsi/api/v1/calls/p_john-mary/uploadLink"));
    assertEquals(Action.CALLER_AUTH, GatewayPaths.actionFor("/jitsi/meet/p_john-mary"));
    assertEquals(Action.CALLER_AUTH, GatewayPaths.actionFor("/jitsi/meet/../api/v1/calls/p_john-mary/uploadLink"));
    assertEquals(Action.CALLER_AUTH, GatewayPaths.actionFor(""));
    assertEquals(Action.CALLER_AUTH, GatewayPaths.actionFor(null));
  }

  @Test
  void onlyAPathUnderThePortalGoesToThePortal() {
    assertTrue(GatewayPaths.isPortalPath("/jitsi/portal/rest/jitsi/userinfo"));
    assertFalse(GatewayPaths.isPortalPath("/jitsi/portal"));
    assertFalse(GatewayPaths.isPortalPath("/jitsi/api/v1/calls/p_john-mary"));
    assertFalse(GatewayPaths.isPortalPath(null));
  }

}
