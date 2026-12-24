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
package org.exoplatform.webconferencing.jitsi.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;

import org.apache.http.Header;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.protocol.HttpClientContext;
import org.apache.http.impl.client.BasicCookieStore;
import org.apache.http.impl.client.CloseableHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.exoplatform.webconferencing.jitsi.JitsiProvider;
import org.exoplatform.webconferencing.jitsi.util.GatewayPaths.Action;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

class JitsiGatewayTest {

  private static final String RFC_1123_COOKIE = "webconf_session_token=token; Expires="
      + DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(40))
      + "; Max-Age=2400; Path=/; Secure; HttpOnly; SameSite=Lax";

  private static final String SESSION_COOKIE  = "probe=1; Path=/";

  private static final String SECRET          = "internal-secret-internal-secret-internal";

  private HttpServer          server;

  private Headers             received;

  private String              receivedPath;

  private String              receivedBody;

  @BeforeEach
  void startServer() throws Exception {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", exchange -> {
      received = exchange.getRequestHeaders();
      receivedPath = exchange.getRequestURI().toString();
      receivedBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Set-Cookie", RFC_1123_COOKIE);
      exchange.getResponseHeaders().add("Set-Cookie", SESSION_COOKIE);
      exchange.sendResponseHeaders(204, -1);
      exchange.close();
    });
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  // Pins the factory JitsiGateway#forward builds its client with
  @Test
  void clientStoresNoCookieAndLeavesSetCookieHeadersUnchanged() throws Exception {
    BasicCookieStore cookieStore = new BasicCookieStore();
    HttpClientContext context = HttpClientContext.create();
    context.setCookieStore(cookieStore);
    String url = "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort() + "/jitsi/portal/rest";

    try (CloseableHttpClient httpClient = JitsiGateway.createHttpClient(null);
        CloseableHttpResponse response = httpClient.execute(new HttpGet(url), context)) {
      List<String> setCookies = Arrays.stream(response.getHeaders("Set-Cookie")).map(Header::getValue).toList();
      assertEquals(List.of(RFC_1123_COOKIE, SESSION_COOKIE), setCookies);
    }
    // No response cookie processing: the interceptor that parses the RFC 1123
    // date, and logs a WARN on it, does not run (the cookie it would accept,
    // probe=1, stays out of the store)
    assertTrue(cookieStore.getCookies().isEmpty(), "Cookies stored: " + cookieStore.getCookies());
  }

  @Test
  void aRequestForTheJitsiServerIsNotSignedAndCarriesNoCookie() {
    new JitsiGateway().forward(serverUrl(), Action.CALLER_AUTH, null, request(null), mock(HttpServletResponse.class));
    assertNotNull(received);
    assertNull(received.getFirst("X-Exoplatform-External-Auth"));
    assertNull(received.getFirst("X-Exoplatform-Auth"));
    assertNull(received.getFirst("Cookie"));
  }

  @Test
  void aRequestForTheJitsiServerCarriesTheTokenOfTheCallerUnchanged() {
    new JitsiGateway().forward(serverUrl(), Action.CALLER_AUTH, null, request("caller-token"), mock(HttpServletResponse.class));
    assertEquals(List.of("caller-token"), received.get("X-Exoplatform-External-Auth"));
    assertNull(received.getFirst("X-Exoplatform-Auth"));
    assertNull(received.getFirst("Cookie"));
  }

  @Test
  void aRequestForThePortalCarriesTheCookiesAndIsSignedForTheCallPageOnly() {
    new JitsiGateway().forward(serverUrl(), Action.INTERNAL_AUTH, SECRET, request("caller-token"), mock(HttpServletResponse.class));
    assertNotNull(received.getFirst("X-Exoplatform-Auth"));
    assertNull(received.getFirst("X-Exoplatform-External-Auth"));
    assertEquals("probe=1;", received.getFirst("Cookie"));

    new JitsiGateway().forward(serverUrl(), Action.NO_AUTH, SECRET, request("caller-token"), mock(HttpServletResponse.class));
    assertNull(received.getFirst("X-Exoplatform-Auth"));
    assertNull(received.getFirst("X-Exoplatform-External-Auth"));
    assertEquals("probe=1;", received.getFirst("Cookie"));
  }

  @Test
  void aPostForTheJitsiServerCarriesItsBody() throws Exception {
    HttpServletRequest request = request("caller-token");
    when(request.getMethod()).thenReturn("POST");
    when(request.getContentType()).thenReturn("text/plain; charset=utf-8");
    when(request.getInputStream()).thenReturn(inputStream("recording-token"));
    new JitsiGateway().forward(serverUrl(), Action.CALLER_AUTH, null, request, mock(HttpServletResponse.class));
    assertEquals("recording-token", receivedBody);
    assertEquals(List.of("caller-token"), received.get("X-Exoplatform-External-Auth"));
  }

  @Test
  void aRequestIsRoutedToTheJitsiServerOrToThePortalByItsPath() throws Exception {
    get("/jitsi/api/v1/calls/call-1/uploadLink", null);
    assertEquals("/jitsi-server/api/v1/calls/call-1/uploadLink", receivedPath);
    assertNull(received.getFirst("X-Exoplatform-External-Auth"));
    assertNull(received.getFirst("X-Exoplatform-Auth"));
    assertNull(received.getFirst("Cookie"));

    get("/jitsi/api/v1/calls/call-1/token", "caller-token");
    assertEquals("/jitsi-server/api/v1/calls/call-1/token", receivedPath);
    assertEquals(List.of("caller-token"), received.get("X-Exoplatform-External-Auth"));

    get("/jitsi/portal/rest/jitsi/calltoken", "caller-token");
    assertEquals("/portal/rest/jitsi/calltoken", receivedPath);
    assertNull(received.getFirst("X-Exoplatform-External-Auth"));
    assertNull(received.getFirst("X-Exoplatform-Auth"));
    assertEquals("probe=1;", received.getFirst("Cookie"));

    get("/jitsi/portal/rest/jitsi/userinfo", null);
    assertEquals("/portal/rest/jitsi/userinfo", receivedPath);
    assertNotNull(received.getFirst("X-Exoplatform-Auth"));
  }

  @Test
  void aLocalResourceIsNotRequestedFromAnotherServer() throws Exception {
    ServletContext context = mock(ServletContext.class);
    HttpServletResponse response = get("/jitsi/resources/pages/none.html", null, context);
    assertNull(received);
    verify(context).getResourceAsStream("/pages/none.html");
    verify(response).sendError(eq(404), anyString());
  }

  @Test
  void withoutTheConnectorOnlyTheLocalResourcesAreServed() throws Exception {
    for (String uri : new String[] { "/jitsi/portal/rest/jitsi/userinfo", "/jitsi/api/v1/calls/call-1/token" }) {
      HttpServletResponse response = route(null, uri);
      verify(response).sendError(eq(503), anyString());
    }
    HttpServletResponse meeting = route(null, "/jitsi/meet/g_space");
    verify(meeting).sendRedirect("/jitsi/resources/pages/error.html");
    HttpServletResponse resource = route(null, "/jitsi/resources/pages/none.html");
    verify(resource).sendError(eq(404), anyString());
    assertNull(received);
  }

  @Test
  void aMeetingPageIsForwardedOnceTheInternalSecretIsReady() throws Exception {
    JitsiProvider.JitsiSettings settings = mock(JitsiProvider.JitsiSettings.class);
    when(settings.getUrl()).thenReturn("http://" + address() + "/jitsi-server");
    JitsiProvider provider = mock(JitsiProvider.class);
    when(provider.getSettings()).thenReturn(settings);

    HttpServletResponse response = route(provider, "/jitsi/meet/g_space");
    verify(response).sendRedirect("/jitsi/resources/pages/error.html");
    assertNull(received);

    when(provider.getInternalAuthSecret()).thenReturn(SECRET);
    route(provider, "/jitsi/meet/g_space");
    assertEquals("/jitsi-server/meet/g_space", receivedPath);
  }

  @Test
  void aRequestToSignIsNotForwardedWithoutTheInternalSecret() throws Exception {
    HttpServletRequest request = request(null);
    when(request.getRequestURI()).thenReturn("/jitsi/portal/rest/jitsi/userinfo");
    HttpServletResponse response = mock(HttpServletResponse.class);

    new JitsiGateway().forward(serverUrl(), Action.INTERNAL_AUTH, null, request, response);

    verify(response).sendError(eq(503), anyString());
    assertNull(received);
  }

  private HttpServletResponse route(JitsiProvider provider, String uri) {
    HttpServletRequest request = request(null);
    HttpServletResponse response = mock(HttpServletResponse.class);
    when(request.getRequestURI()).thenReturn(uri);
    when(request.getServletContext()).thenReturn(mock(ServletContext.class));
    when(request.getScheme()).thenReturn("http");
    when(request.getServerName()).thenReturn(server.getAddress().getHostString());
    when(request.getServerPort()).thenReturn(server.getAddress().getPort());
    new JitsiGateway().route(provider, request, response);
    return response;
  }

  private void get(String uri, String callerToken) throws Exception {
    get(uri, callerToken, mock(ServletContext.class));
  }

  private HttpServletResponse get(String uri, String callerToken, ServletContext context) throws Exception {
    JitsiProvider.JitsiSettings settings = mock(JitsiProvider.JitsiSettings.class);
    when(settings.getUrl()).thenReturn("http://" + address() + "/jitsi-server");
    JitsiProvider provider = mock(JitsiProvider.class);
    when(provider.getSettings()).thenReturn(settings);
    when(provider.getInternalAuthSecret()).thenReturn(SECRET);

    HttpServletRequest request = request(callerToken);
    HttpServletResponse response = mock(HttpServletResponse.class);
    when(request.getRequestURI()).thenReturn(uri);
    when(request.getServletContext()).thenReturn(context);
    when(request.getScheme()).thenReturn("http");
    when(request.getServerName()).thenReturn(server.getAddress().getHostString());
    when(request.getServerPort()).thenReturn(server.getAddress().getPort());
    new JitsiGateway().route(provider, request, response);
    return response;
  }

  private static ServletInputStream inputStream(String content) {
    ByteArrayInputStream bytes = new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    return new ServletInputStream() {
      @Override
      public int read() {
        return bytes.read();
      }

      @Override
      public boolean isFinished() {
        return bytes.available() == 0;
      }

      @Override
      public boolean isReady() {
        return true;
      }

      @Override
      public void setReadListener(ReadListener listener) {
        throw new UnsupportedOperationException();
      }
    };
  }

  private String address() {
    return server.getAddress().getHostString() + ":" + server.getAddress().getPort();
  }

  private String serverUrl() {
    return "http://" + address() + "/api/v1/calls/call-1";
  }

  private HttpServletRequest request(String callerToken) {
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getMethod()).thenReturn("GET");
    when(request.getCookies()).thenReturn(new Cookie[] { new Cookie("probe", "1") });
    when(request.getHeader("X-Exoplatform-External-Auth")).thenReturn(callerToken);
    return request;
  }
}
