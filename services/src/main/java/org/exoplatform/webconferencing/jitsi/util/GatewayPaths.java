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

import java.util.Set;

/**
 * The portal paths the Jitsi gateway signs with the internal secret when it
 * forwards a request to the portal. The call page reaches the portal through
 * the gateway for these three paths only. Any other portal path is forwarded
 * without a service token.
 */
public class GatewayPaths {

  /**
   * How the gateway authenticates a request it forwards.
   */
  public enum Action {

    /** Signed with the external secret, for the Jitsi server. */
    EXTERNAL_AUTH,
    /** Signed with the internal secret, for the portal. */
    INTERNAL_AUTH,
    /** The caller's cookies only, no service token. */
    NO_AUTH
  }

  private static final Set<String> CALL_PAGE_SERVICES = Set.of("/jitsi/portal/rest/jitsi/userinfo",
                                                               "/jitsi/portal/rest/jitsi/token",
                                                               "/jitsi/portal/rest/jitsi/resources/version");

  private GatewayPaths() {
    // Static helper
  }

  /**
   * Tells whether the gateway signs a request to the given path. The path is
   * compared as the client sent it, so that a path spelled any other way, with
   * dot segments or a matrix parameter, is not signed.
   *
   * @param requestUri the request URI as the gateway receives it, without the
   *          query string
   * @return true when the request is one the call page sends through the
   *         gateway
   */
  public static boolean isCallPageService(String requestUri) {
    return requestUri != null && CALL_PAGE_SERVICES.contains(requestUri);
  }

  /**
   * Gives the authentication of a request the gateway forwards to the portal:
   * the internal secret for a request of the call page, and none for any other.
   *
   * @param requestUri the request URI as the gateway receives it, without the
   *          query string
   * @return {@link Action#INTERNAL_AUTH} for a request of the call page,
   *         {@link Action#NO_AUTH} for any other
   */
  public static Action actionFor(String requestUri) {
    return isCallPageService(requestUri) ? Action.INTERNAL_AUTH : Action.NO_AUTH;
  }

}
