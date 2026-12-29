/*
 * Copyright (C) 2003-2017 eXo Platform SAS.
 *
 * This is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation; either version 2.1 of
 * the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this software; if not, write to the Free
 * Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
 * 02110-1301 USA, or see the FSF site: http://www.fsf.org.
 */
package org.exoplatform.webconferencing.jitsi;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.exoplatform.commons.api.settings.SettingValue;
import org.exoplatform.commons.api.settings.data.Context;
import org.exoplatform.commons.api.settings.data.Scope;
import org.exoplatform.container.configuration.ConfigurationException;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.core.profile.settings.IMType;
import org.exoplatform.social.core.profile.settings.UserProfileSettingsService;
import org.exoplatform.social.core.space.model.Space;
import org.exoplatform.social.core.space.spi.SpaceService;
import org.exoplatform.webconferencing.ActiveCallProvider;
import org.exoplatform.webconferencing.CallProvider;
import org.exoplatform.webconferencing.InstallationSecret;
import org.exoplatform.webconferencing.InstallationSecretService;
import org.exoplatform.webconferencing.UserInfo.IMInfo;
import org.exoplatform.commons.api.settings.SettingService;

/**
 * Jitsi provider implementation.
 * 
 * Created by The eXo Platform SAS.
 *
 * @author <a href="mailto:pnedonosko@exoplatform.com">Peter Nedonosko</a>
 * @version $Id: MyConnectorProvider.java 00000 Mar 30, 2017 pnedonosko $
 */
public class JitsiProvider extends CallProvider {

  /** The Constant LOG. */
  protected static final Log LOG                         = ExoLogger.getLogger(JitsiProvider.class);

  /** The Constant TYPE. */
  public static final String TYPE                        = "jitsi";

  /** The Constant CONFIG_CLIENT_SECRET. */
  public static final String CONFIG_CLIENT_SECRET        = "client-secret";

  /** The Constant CONFIG_EXTERNAL_AUTH_SECRET. */
  public static final String CONFIG_INTERNAL_AUTH_SECRET = "internal-auth-secret";

  /** The Constant CONFIG_EXTERNAL_AUTH_SECRET. */
  public static final String CONFIG_EXTERNAL_AUTH_SECRET = "external-auth-secret";

  /** The Constant CONFIG_SERVICE_URL. */
  public static final String CONFIG_SERVICE_URL          = "service-url";

  /** The Constant TITLE. */
  public static final String TITLE                       = "Jitsi";

  /** The Constant VERSION. */
  public static final String VERSION                     = "1.0.0";

  /** The path a Jitsi meeting link carries before its call id. */
  public static final String CALL_URL_PATH               = "/jitsi/meet/";

  /** The name under which the internal auth secret is resolved. */
  static final String        INTERNAL_AUTH_SECRET_NAME           = "webconferencing.jitsi.internal.secret";

  /** SHA-256 of a value that does not count as an own secret. */
  static final String        INTERNAL_AUTH_SECRET_REFUSED_SHA256 =
                                                                 "80f58b2beb96cebaeee61b9c9af5746457494034703a3cf356b28e60e1e07dfc";

  /** SHA-256 of another value that does not count as an own secret. */
  static final String        EXTERNAL_AUTH_SECRET_REFUSED_SHA256 =
                                                                 "fbec54cbe3e2fd8d4893b3e681e50d10be9bacf9798c810b5ec0fd960542446c";

  /**
   * SHA-256 of the values that do not count as an own secret, the same for the
   * internal and the external auth secret: the two above and one of the secret
   * of the call sessions.
   */
  private static final String[] REFUSED_SHA256                   = { INTERNAL_AUTH_SECRET_REFUSED_SHA256,
      EXTERNAL_AUTH_SECRET_REFUSED_SHA256, "059ad5e40ec22575e696893fdbaca768594b74f66e58337f0b3ea103f34a6208" };

  /** Logged when the external auth secret cannot be used. */
  static final String        EXTERNAL_AUTH_SECRET_MISSING        =
                                                          "Jitsi calls are disabled. Set webconferencing.jitsi.external.secret to a new random value of at least 32 characters, and EXO_JWT_SECRET of the call service to the same value.";

  /**
   * Settings for Jitsi provider.
   */
  public class JitsiSettings extends Settings {

    /**
     * Gets the url.
     *
     * @return the url
     */
    public String getUrl() {
      return JitsiProvider.this.getUrl();
    }

  }

  /**
   * IM info for user profile.
   */
  public class JitsiIMInfo extends IMInfo {

    /**
     * Instantiates a new Jitsi IM info.
     *
     * @param id the id
     */
    protected JitsiIMInfo(String id) {
      super(TYPE, id);
    }

    // You may add other specific methods here. Getters will be serialized to JSON and available on client
    // side (in Javascript provider module).
  }

  /** The internal auth secret, which may not be resolved yet. */
  private final InstallationSecret internalAuthSecret;

  /** The external auth secret. */
  protected final String externalAuthSecret;

  /** The connector web-services URL (will be used to generate Call page URLs). */
  protected final String url;

  private SettingService settingsService;
  private SpaceService    spaceService;
  private IdentityManager identityManager;


  /**
   * Instantiates a new JitsiProvider provider.
   *
   * @param profileSettings the profile settings
   * @param params the params (from configuration.xml)
   * @param installationSecretService prepares the internal auth secret
   * @throws ConfigurationException when the external auth secret or the service
   *           url cannot be used: the provider is not registered then
   */
  public JitsiProvider(UserProfileSettingsService profileSettings,
                       InitParams params,
                       SettingService settingService,
                       IdentityManager identityManager,
                       SpaceService spaceService,
                       InstallationSecretService installationSecretService)
      throws ConfigurationException {
    super(params);
    this.externalAuthSecret = checkExternalAuthSecret(this.config.get(CONFIG_EXTERNAL_AUTH_SECRET));

    String serviceUrl = this.config.get(CONFIG_SERVICE_URL);
    if (serviceUrl == null || (serviceUrl = serviceUrl.trim()).length() == 0) {
      throw new ConfigurationException(CONFIG_SERVICE_URL + " required and should be non empty.");
    }
    this.url = serviceUrl;

    String configuredInternalAuthSecret = this.config.get(CONFIG_INTERNAL_AUTH_SECRET);
    this.internalAuthSecret =
                            installationSecretService.prepare(INTERNAL_AUTH_SECRET_NAME,
                                                              configuredInternalAuthSecret == null ? null
                                                                                                   : configuredInternalAuthSecret.trim(),
                                                              REFUSED_SHA256);

    if (profileSettings != null) {
      // add plugin programmatically as it's an integral part of the provider
      profileSettings.addIMType(new IMType(TYPE, TITLE));
    }

    this.settingsService = settingService;
    this.identityManager = identityManager;
    this.spaceService=spaceService;
  }

  /**
   * Instantiates a new JitsiProvider provider. This constructor can be used in environments when no
   * {@link UserProfileSettingsService} found (e.g. in test environments).
   *
   * @param params the params (from configuration.xml)
   * @throws ConfigurationException the configuration exception
   */
  public JitsiProvider(InitParams params,
                       SettingService settingService,
                       IdentityManager identityManager,
                       SpaceService spaceService,
                       InstallationSecretService installationSecretService)
      throws ConfigurationException {
    this(null, params, settingService, identityManager, spaceService, installationSecretService);
  }

  /**
   * Gets the internal auth secret: the configured one when it can be used,
   * otherwise the one generated and stored for the installation. It never
   * waits.
   *
   * @return the internal auth secret, or <code>null</code> while it is not
   *         resolved: nothing is to be signed or verified then
   */
  public String getInternalAuthSecret() {
    return this.internalAuthSecret.get();
  }

  /**
   * Gets the external auth secret.
   *
   * @return the external auth secret
   */
  public String getExternalAuthSecret() {
    return this.externalAuthSecret;
  }

  /**
   * Gets the settings.
   *
   * @return the settings
   */
  public JitsiSettings getSettings() {
    return new JitsiSettings();
  }

  /**
   * Gets the url.
   *
   * @return the url
   */
  public String getUrl() {
    return url;
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public IMInfo getIMInfo(String imId) {
    // TODO here you can validate, extend or do any other IM id preparations
    return new JitsiIMInfo(imId);
  }

  @Override
  public List<ActiveCallProvider> getActiveProvidersForSpace(String spaceId) {
    Space space = spaceService.getSpaceById(spaceId);
    if (space!=null) {

      return new ArrayList<>(List.of(new ActiveCallProvider("jitsi", TITLE, null, true, isConfiguredForIdentity(space.getPrettyName()))));
    } else {
      return new ArrayList<>();
    }

  }

  /**
   * {@inheritDoc}
   */
  @Override
  public String getType() {
    return TYPE;
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public String[] getSupportedTypes() {
    return new String[] { getType() };
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public String getTitle() {
    return TITLE;
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public String getDescription(Locale locale) {
    // TODO Implement i18n description of the provider
    return super.getDescription(locale);
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public String getVersion() {
    return VERSION;
  }

  /**
   * Reads the call id out of a Jitsi meeting link, as the
   * {@code findCallId(url)} of {@code webconferencing-jitsi.js} does: the
   * segment after {@value #CALL_URL_PATH}, without the query string the agenda
   * appends ({@code ?inviteId=}).
   *
   * @param url a meeting link
   * @return the call id, or <code>null</code> when the link is not a Jitsi
   *         meeting
   */
  @Override
  public String findCallId(String url) {
    return extractCallId(url);
  }

  /**
   * Reads the call id out of a Jitsi meeting link: the segment after
   * {@value #CALL_URL_PATH}, up to a query string, a fragment or a further
   * path segment.
   *
   * @param url a meeting link
   * @return the call id, or <code>null</code> when the link holds none
   */
  public static String extractCallId(String url) {
    if (url == null) {
      return null;
    }
    int meetBase = url.indexOf(CALL_URL_PATH);
    if (meetBase < 0) {
      return null;
    }
    int idFrom = meetBase + CALL_URL_PATH.length();
    int idTo = url.length();
    for (char separator : new char[] { '?', '#', '/' }) {
      int index = url.indexOf(separator, idFrom);
      if (index >= 0 && index < idTo) {
        idTo = index;
      }
    }
    String callId = url.substring(idFrom, idTo).trim();
    return callId.isEmpty() ? null : callId;
  }


  private static String checkExternalAuthSecret(String secret) throws ConfigurationException {
    String trimmed = secret == null ? "" : secret.trim();
    // Refuses a blank or unresolved value, a refused hash and less than 32 bytes
    if (!InstallationSecretService.isOwnSecret(trimmed, REFUSED_SHA256)) {
      LOG.error(EXTERNAL_AUTH_SECRET_MISSING);
      throw new ConfigurationException("The Jitsi connector is not registered");
    }
    return trimmed;
  }

  @Override
  public void setConfiguredForIdentity(String spaceId, boolean configured) {
    this.settingsService.set(Context.GLOBAL,
                             Scope.SPACE.id(spaceId),
                             String.valueOf(this.getType()),
                             new SettingValue<>(configured));
  }


  @Override
  public boolean isConfiguredForIdentity(String remoteId) {
    Space space = spaceService.getSpaceByPrettyName(remoteId);
    if (space!=null) {
      SettingValue settingValue = this.settingsService.get(Context.GLOBAL,
                                                           Scope.SPACE.id(space.getId()),
                                                           String.valueOf(this.getType()));
      return settingValue == null || Boolean.parseBoolean(settingValue.getValue().toString());
    } else {
      //jitsi is always configured for other than spaces
      return true;
    }

  }
}
