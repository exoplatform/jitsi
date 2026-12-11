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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;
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

import com.sun.net.httpserver.HttpServer;

class JitsiGatewayTest {

  private static final String RFC_1123_COOKIE = "webconf_session_token=token; Expires="
      + DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(40))
      + "; Max-Age=2400; Path=/; Secure; HttpOnly; SameSite=Lax";

  private static final String SESSION_COOKIE  = "probe=1; Path=/";

  private HttpServer          server;

  @BeforeEach
  void startServer() throws Exception {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", exchange -> {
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
}
