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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.exoplatform.commons.api.settings.SettingService;
import org.exoplatform.commons.api.settings.SettingValue;
import org.exoplatform.webconferencing.UploadFileInfo;
import org.json.JSONObject;

/**
 * What a server keeps of the recordings, over time.
 */
class RecordingOwnerStorageTest {

  /** The time of the day, which dates what is saved. */
  private final AtomicLong          wallClock = new AtomicLong(Duration.ofDays(20000).toMillis());

  /** The time the server measures, whose values wrap around after half an hour. */
  private final AtomicLong          nanoTime  = new AtomicLong(Long.MAX_VALUE - Duration.ofMinutes(30).toNanos());

  /** The settings in the store, in the order they are listed. */
  private final Map<String, String> settings  = new LinkedHashMap<>();

  private final SettingService      settingService = mock(SettingService.class);

  private RecordingOwnerStorage     storage;

  @BeforeEach
  void setUp() {
    Clock clock = mock(Clock.class);
    when(clock.millis()).thenAnswer(invocation -> wallClock.get());
    doAnswer(invocation -> {
      SettingValue<?> value = invocation.getArgument(3);
      settings.put(invocation.getArgument(2), String.valueOf(value.getValue()));
      return null;
    }).when(settingService).set(any(), any(), anyString(), any());
    doAnswer(invocation -> {
      String value = settings.get(invocation.<String> getArgument(2));
      return value == null ? null : SettingValue.create(value);
    }).when(settingService).getFromStore(any(), any(), anyString());
    doAnswer(invocation -> {
      settings.remove(invocation.<String> getArgument(2));
      return null;
    }).when(settingService).remove(any(), any(), anyString());
    doAnswer(invocation -> {
      Map<String, SettingValue<String>> values = new LinkedHashMap<>();
      settings.forEach((name, value) -> values.put(name, SettingValue.create(value)));
      return values;
    }).when(settingService).getSettingsByContextAndScope(anyString(), anyString(), anyString(), anyString());
    storage = new RecordingOwnerStorage(settingService, clock, nanoTime::get);
  }

  /**
   * What is kept is read for 24 hours and removed by a save once it is 48 hours
   * old, never between: what is saved again is not removed by a save that runs at
   * the same moment. Mutants: removed once 24 hours old; kept 72 hours.
   */
  @Test
  void whatIsKeptIsReadForADayAndRemovedAfterTwo() {
    storage.save(recording("first"));
    String first = settings.keySet().iterator().next();
    pass(Duration.ofHours(23).plusMinutes(59));
    assertNotNull(storage.find("first"));
    pass(Duration.ofMinutes(2));
    assertNull(storage.find("first"));
    pass(Duration.ofHours(23).plusMinutes(58));
    storage.save(recording("second"));
    assertTrue(settings.containsKey(first), settings.toString());
    // One hour later, so that the server removes again
    pass(Duration.ofHours(1));
    storage.save(recording("third"));
    assertFalse(settings.containsKey(first), settings.toString());
    assertEquals(2, settings.size(), settings.toString());
  }

  /**
   * A server lists what to remove once an hour at most, whatever the number of
   * saves, and measures the hour with a time that no change of the clock moves.
   * Mutants: a list at each save; the hour measured with the clock; the values of
   * the measured time compared as they are.
   */
  @Test
  void aServerLooksForWhatToRemoveOnceAnHourAtMost() {
    storage.save(recording("first"));
    verifyListed(1);
    pass(Duration.ofMinutes(10));
    storage.save(recording("first"));
    pass(Duration.ofMinutes(49));
    storage.save(recording("first"));
    verifyListed(1);
    // The clock of the server is set back by a day
    wallClock.addAndGet(-Duration.ofDays(1).toMillis());
    pass(Duration.ofMinutes(1));
    storage.save(recording("first"));
    verifyListed(2);
    pass(Duration.ofMinutes(59));
    storage.save(recording("first"));
    verifyListed(2);
    pass(Duration.ofMinutes(1));
    storage.save(recording("first"));
    verifyListed(3);
  }

  /**
   * A setting that cannot be read is removed, and one that cannot be removed
   * leaves the others to be. Mutants: an unreadable setting kept; the failure of
   * one stopping the others.
   */
  @Test
  void oneSettingThatCannotBeReadOrRemovedDoesNotStopTheOthers() {
    settings.put("unreadable", "not a JSON value");
    settings.put("stuck", savedBefore(Duration.ofHours(49)));
    settings.put("outdated", savedBefore(Duration.ofHours(49)));
    settings.put("recent", savedBefore(Duration.ofHours(47)));
    doThrow(new IllegalStateException("unavailable")).when(settingService).remove(any(), any(), eq("stuck"));
    storage.save(recording("first"));
    assertFalse(settings.containsKey("unreadable"), settings.toString());
    assertFalse(settings.containsKey("outdated"), settings.toString());
    assertTrue(settings.containsKey("stuck"), settings.toString());
    assertTrue(settings.containsKey("recent"), settings.toString());
    assertEquals(3, settings.size(), settings.toString());
  }

  /** Lets some time pass, on the clock as on the time the server measures. */
  private void pass(Duration time) {
    wallClock.addAndGet(time.toMillis());
    nanoTime.addAndGet(time.toNanos());
  }

  private void verifyListed(int times) {
    verify(settingService, times(times)).getSettingsByContextAndScope(anyString(), anyString(), anyString(), anyString());
  }

  private String savedBefore(Duration age) {
    return new JSONObject().put("savedDate", wallClock.get() - age.toMillis()).toString();
  }

  private static UploadFileInfo recording(String callId) {
    return new UploadFileInfo(callId, "john", "user", "john", List.of("john", "mary"));
  }
}
