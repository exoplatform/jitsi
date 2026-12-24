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
package org.exoplatform.webconferencing.jitsi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.MockedStatic;
import org.slf4j.LoggerFactory;

import org.exoplatform.commons.api.settings.SettingService;
import org.exoplatform.container.configuration.ConfigurationException;
import org.exoplatform.container.configuration.ConfigurationUnmarshaller;
import org.exoplatform.container.xml.Configuration;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.PropertiesParam;
import org.exoplatform.webconferencing.InstallationSecret;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.core.space.spi.SpaceService;
import org.exoplatform.webconferencing.InstallationSecretService;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * The secrets the Jitsi connector needs: the external one is configured, the
 * internal one is configured or generated and stored.
 */
class JitsiProviderSecretsTest {

  private static final String         EXTERNAL_SECRET = "external-secret-external-secret-external";

  private static final String         INTERNAL_SECRET = "internal-secret-internal-secret-internal";

  private static final Path           CONFIGURATION   =
                                                      Path.of("..", "webapp", "src", "main", "webapp", "WEB-INF", "conf", "jitsi", "configuration.xml");

  /** The hashes each of the two secrets refuses. */
  private static final String[]       REFUSED_SHA256  = { "80f58b2beb96cebaeee61b9c9af5746457494034703a3cf356b28e60e1e07dfc",
      "fbec54cbe3e2fd8d4893b3e681e50d10be9bacf9798c810b5ec0fd960542446c",
      "059ad5e40ec22575e696893fdbaca768594b74f66e58337f0b3ea103f34a6208" };

  private InstallationSecretService   secrets;

  private InstallationSecret          internalSecret;

  private ListAppender<ILoggingEvent> logs;

  @BeforeEach
  void setUp() {
    secrets = mock(InstallationSecretService.class);
    internalSecret = mock(InstallationSecret.class);
    when(secrets.prepare(anyString(), nullable(String.class), any(String[].class))).thenReturn(internalSecret);
    logs = new ListAppender<>();
    logs.start();
    providerLogger().addAppender(logs);
  }

  @AfterEach
  void tearDown() {
    providerLogger().detachAppender(logs);
  }

  @Test
  void theShippedConfigurationGivesNoDefaultSecret() throws Exception {
    InitParams params = shippedParams();
    PropertiesParam properties = params.getPropertiesParam("provider-configuration");
    assertEquals("", properties.getProperty(JitsiProvider.CONFIG_INTERNAL_AUTH_SECRET));
    assertEquals("", properties.getProperty(JitsiProvider.CONFIG_EXTERNAL_AUTH_SECRET));
    assertThrows(ConfigurationException.class, () -> provider(params));
  }

  @Test
  void anExternalSecretThatCannotBeUsedRefusesTheProviderWithOneErrorNamingTheProperty() {
    for (String refused : new String[] { null, "", "   ", "${webconferencing.jitsi.external.secret}",
        "a".repeat(31), "  " + "a".repeat(31) + "  " }) {
      logs.list.clear();
      assertThrows(ConfigurationException.class, () -> provider(params(INTERNAL_SECRET, refused)), refused);
      List<String> errors = logs.list.stream()
                                     .filter(event -> event.getLevel() == Level.ERROR)
                                     .map(ILoggingEvent::getFormattedMessage)
                                     .toList();
      assertEquals(List.of("Jitsi calls are disabled. Set webconferencing.jitsi.external.secret to a new random value of at least 32 characters, and EXO_JWT_SECRET of the call service to the same value."),
                   errors,
                   refused);
    }
    verifyNoInteractions(secrets);
  }

  @Test
  void anExternalSecretOfAtLeast32BytesIsKept() throws Exception {
    assertEquals("a".repeat(32), provider(params(INTERNAL_SECRET, "  " + "a".repeat(32) + " ")).getExternalAuthSecret());
    // 16 characters of 2 bytes each
    assertEquals("é".repeat(16), provider(params(INTERNAL_SECRET, "é".repeat(16))).getExternalAuthSecret());
  }

  @Test
  void anExternalSecretWithOneOfTheRefusedHashesRefusesTheProvider() {
    for (String hash : REFUSED_SHA256) {
      try (MockedStatic<InstallationSecretService> own = mockStatic(InstallationSecretService.class,
                                                                    Mockito.CALLS_REAL_METHODS)) {
        // Stands for a configured value that has this hash
        own.when(() -> InstallationSecretService.isOwnSecret(eq(EXTERNAL_SECRET), any(String[].class)))
           .thenAnswer(invocation -> !Arrays.asList((String[]) invocation.getRawArguments()[1]).contains(hash));
        assertThrows(ConfigurationException.class, () -> provider(params(INTERNAL_SECRET, EXTERNAL_SECRET)), hash);
      }
    }
  }

  @Test
  void anInternalSecretWithOneOfTheRefusedHashesIsReplacedAsAnUnsetOne() throws Exception {
    InstallationSecret generated = mock(InstallationSecret.class);
    when(generated.get()).thenReturn("generated-secret-generated-secret-gen");
    InstallationSecret configured = mock(InstallationSecret.class);
    when(configured.get()).thenReturn(INTERNAL_SECRET);
    for (String hash : REFUSED_SHA256) {
      // Stands for a configured value that has this hash
      when(secrets.prepare(anyString(), eq(INTERNAL_SECRET), any(String[].class)))
          .thenAnswer(invocation -> Arrays.asList(invocation.getArguments()).contains(hash) ? generated : configured);

      assertEquals("generated-secret-generated-secret-gen",
                   provider(params(INTERNAL_SECRET, EXTERNAL_SECRET)).getInternalAuthSecret(),
                   hash);
    }
  }

  @Test
  void aUsableConfiguredInternalSecretIsKept() throws Exception {
    InstallationSecretService real = new InstallationSecretService(null, null, null);
    JitsiProvider provider = new JitsiProvider(params("  " + INTERNAL_SECRET + " ", EXTERNAL_SECRET),
                                               mock(SettingService.class),
                                               mock(IdentityManager.class),
                                               mock(SpaceService.class),
                                               real);
    assertEquals(INTERNAL_SECRET, provider.getInternalAuthSecret());
  }

  @Test
  void theInternalSecretIsPreparedWithItsNameItsTrimmedValueAndTheRefusedHashes() throws Exception {
    provider(params("  short ", EXTERNAL_SECRET));
    verify(secrets).prepare("webconferencing.jitsi.internal.secret", "short", REFUSED_SHA256);
  }

  @Test
  void theInternalSecretIsReadAtEachUseSoThatOneResolvedLaterIsUsed() throws Exception {
    when(internalSecret.get()).thenReturn(null, INTERNAL_SECRET);
    JitsiProvider provider = provider(params(null, EXTERNAL_SECRET));
    verify(secrets).prepare(anyString(), isNull(), any(String[].class));

    assertNull(provider.getInternalAuthSecret());
    assertEquals(INTERNAL_SECRET, provider.getInternalAuthSecret());
  }

  private JitsiProvider provider(InitParams params) throws ConfigurationException {
    return new JitsiProvider(params,
                             mock(SettingService.class),
                             mock(IdentityManager.class),
                             mock(SpaceService.class),
                             secrets);
  }

  private InitParams params(String internalSecret, String externalSecret) {
    PropertiesParam properties = new PropertiesParam();
    properties.setName("provider-configuration");
    properties.setProperty(JitsiProvider.CONFIG_SERVICE_URL, "https://jitsi.example.com");
    if (internalSecret != null) {
      properties.setProperty(JitsiProvider.CONFIG_INTERNAL_AUTH_SECRET, internalSecret);
    }
    if (externalSecret != null) {
      properties.setProperty(JitsiProvider.CONFIG_EXTERNAL_AUTH_SECRET, externalSecret);
    }
    InitParams params = new InitParams();
    params.addParam(properties);
    return params;
  }

  private InitParams shippedParams() throws Exception {
    Configuration configuration = new ConfigurationUnmarshaller().unmarshall(CONFIGURATION.toUri().toURL());
    return configuration.getExternalComponentPlugins("org.exoplatform.webconferencing.WebConferencingService")
                        .getComponentPlugins()
                        .get(0)
                        .getInitParams();
  }

  private static Logger providerLogger() {
    return (Logger) LoggerFactory.getLogger(JitsiProvider.class.getName());
  }
}
