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
package org.exoplatform.webconferencing.jitsi.storage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import org.exoplatform.commons.api.settings.SettingService;
import org.exoplatform.commons.api.settings.SettingValue;
import org.exoplatform.commons.api.settings.data.Context;
import org.exoplatform.commons.api.settings.data.Scope;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.webconferencing.UploadFileInfo;

/**
 * Keeps who a recording of a call belongs to (its owner, the owner's type, the
 * moderator and the participants) in the platform's settings, one setting per
 * call, so that every platform server, and a server that restarted, reads it.
 * What is kept can be read for {@link #LIFETIME} after it is last saved. A later
 * save removes it once it is {@link #RETENTION} old: later than it stops being
 * read, so that a removal does not take what another server saves again at the
 * same moment. A call saved again after more than {@link #RETENTION}, while a
 * save removes it, is the case where it does.
 */
public class RecordingOwnerStorage {

  /** How long what is kept of a call can be read after it is last saved. */
  public static final Duration LIFETIME         = Duration.ofHours(24);

  /** How long what is kept of a call stays, at least, after it is last saved. */
  public static final Duration RETENTION        = Duration.ofHours(48);

  /** How often, at most, a server looks for what to remove. */
  private static final Duration CLEANUP_INTERVAL = Duration.ofHours(1);

  private static final Scope   SCOPE            = Scope.APPLICATION.id("JitsiRecordingOwner");

  private static final Log     LOG              = ExoLogger.getLogger(RecordingOwnerStorage.class);

  private final SettingService settingService;

  /** Dates what is saved, the same way on every server. */
  private final Clock          clock;

  /** Measures the time between two removals on this server. */
  private final LongSupplier   nanoTime;

  /** The value of {@link #nanoTime} from which this server removes again. */
  private final AtomicLong     nextCleanup;

  public RecordingOwnerStorage(SettingService settingService) {
    this(settingService, Clock.systemUTC(), System::nanoTime);
  }

  RecordingOwnerStorage(SettingService settingService, Clock clock, LongSupplier nanoTime) {
    this.settingService = settingService;
    this.clock = clock;
    this.nanoTime = nanoTime;
    this.nextCleanup = new AtomicLong(nanoTime.getAsLong());
  }

  /**
   * Keeps who a recording of a call belongs to, in place of what is kept of that
   * call. At most once an hour on each server, a save also removes the settings
   * of the calls last saved more than {@link #RETENTION} ago: one query reads the
   * settings of this class, then each of them to remove is removed.
   *
   * @param recording the call id, the owner and its type, the moderator and the
   *          participants
   */
  public void save(UploadFileInfo recording) {
    JSONObject value = new JSONObject().put("owner", recording.getIdentity())
                                       .put("type", recording.getType())
                                       .put("moderator", recording.getUser())
                                       .put("participants", recording.getParticipants())
                                       .put("savedDate", clock.millis());
    settingService.set(Context.GLOBAL, SCOPE, key(recording.getCallId()), SettingValue.create(value.toString()));
    removeOutdated();
  }

  /**
   * Reads who a recording of a call belongs to, from the store: the cache of a
   * server does not tell what another server saved.
   *
   * @param callId the id of the call
   * @return what is kept of the call, or null when nothing is saved for it during
   *         the last {@link #LIFETIME}
   */
  public UploadFileInfo find(String callId) {
    SettingValue<?> setting = settingService.getFromStore(Context.GLOBAL, SCOPE, key(callId));
    if (setting == null) {
      return null;
    }
    JSONObject value = new JSONObject(String.valueOf(setting.getValue()));
    if (isSavedBefore(value, LIFETIME)) {
      return null;
    }
    JSONArray kept = value.getJSONArray("participants");
    List<String> participants = new ArrayList<>(kept.length());
    for (int i = 0; i < kept.length(); i++) {
      participants.add(kept.getString(i));
    }
    return new UploadFileInfo(callId,
                              value.getString("owner"),
                              value.getString("type"),
                              value.getString("moderator"),
                              participants);
  }

  private void removeOutdated() {
    long now = nanoTime.getAsLong();
    long due = nextCleanup.get();
    // A difference, since the values of nanoTime have no origin
    if (now - due < 0 || !nextCleanup.compareAndSet(due, now + CLEANUP_INTERVAL.toNanos())) {
      return;
    }
    try {
      settingService.getSettingsByContextAndScope(Context.GLOBAL.getName(), Context.GLOBAL.getId(), SCOPE.getName(), SCOPE.getId())
                    .forEach(this::removeIfOutdated);
    } catch (RuntimeException e) {
      // What is saved stays: a later removal takes what this one leaves
      LOG.warn("Cannot list the outdated recording owners", e);
    }
  }

  private void removeIfOutdated(String name, SettingValue<?> setting) {
    try {
      if (isToRemove(setting)) {
        settingService.remove(Context.GLOBAL, SCOPE, name);
      }
    } catch (RuntimeException e) {
      LOG.warn("Cannot remove the outdated recording owner {}", name, e);
    }
  }

  /** What is old enough to be removed, and what cannot be read. */
  private boolean isToRemove(SettingValue<?> setting) {
    try {
      return isSavedBefore(new JSONObject(String.valueOf(setting.getValue())), RETENTION);
    } catch (JSONException e) {
      return true;
    }
  }

  private boolean isSavedBefore(JSONObject value, Duration age) {
    return value.optLong("savedDate") < clock.millis() - age.toMillis();
  }

  /**
   * The name of the setting of a call: a digest of its id, since a call id may
   * be longer than the name of a setting.
   */
  private static String key(String callId) {
    try {
      return HexFormat.of()
                      .formatHex(MessageDigest.getInstance("SHA-256").digest(callId.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }
}
