/*
 * Copyright (c) 2026 Jannis Munz
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.cantonsmart.internal;

import static org.openhab.binding.cantonsmart.internal.CantonBindingConstants.*;
import static org.openhab.binding.cantonsmart.internal.protocol.CantonFrame.*;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.openhab.binding.cantonsmart.internal.SerialCommandQueue.Coalesce;
import org.openhab.binding.cantonsmart.internal.discovery.LssdpScanner;
import org.openhab.binding.cantonsmart.internal.protocol.CantonFrame;
import org.openhab.binding.cantonsmart.internal.protocol.CantonSources;
import org.openhab.binding.cantonsmart.internal.protocol.DeviceState;
import org.openhab.binding.cantonsmart.internal.protocol.DeviceState.Aspect;
import org.openhab.binding.cantonsmart.internal.protocol.LuciClient;
import org.openhab.binding.cantonsmart.internal.protocol.MenuSetting;
import org.openhab.binding.cantonsmart.internal.protocol.ModelProfile;
import org.openhab.binding.cantonsmart.internal.protocol.ModelProfile.ModelInfo;
import org.openhab.binding.cantonsmart.internal.protocol.SoundMode;
import org.openhab.binding.cantonsmart.internal.protocol.TunnelAccess;
import org.openhab.binding.cantonsmart.internal.protocol.TunnelClient;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.IncreaseDecreaseType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.thing.type.ChannelTypeUID;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.StateOption;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handler for one Canton Smart device.
 *
 * Design rules (see README and docs/PROTOCOL.md):
 * <ul>
 * <li>All device I/O of one device runs one job at a time through a {@link SerialCommandQueue}; the openHAB event
 * thread only enqueues. Read-modify-write sequences run inside one job and one tunnel session, reading the current
 * values from the device first. If a needed value cannot be read, nothing is written.</li>
 * <li>Channels only show values confirmed by the device ({@link DeviceState}). A command never changes a channel by
 * itself; after a command the value is read back.</li>
 * <li>ONLINE requires a valid answer of the device (STANDBY GET), not just an open TCP connection. A device that
 * answers in standby is ONLINE with power OFF; a device that does not answer is OFFLINE after
 * {@value #FAILURES_UNTIL_OFFLINE} failed attempts, and its channels become UNDEF.</li>
 * <li>User commands other than power need the device switched on. If power on fails, waiting commands are
 * discarded.</li>
 * <li>Every job belongs to a {@link Session}; jobs, timers and callbacks of an old session never publish.</li>
 * <li>Initialisation and polling only read. SET commands are sent exclusively on a user command.</li>
 * </ul>
 *
 * @author Jannis Munz - Initial contribution
 */
public class CantonHandler extends BaseThingHandler {

    static final long REQUEST_TIMEOUT_MS = 2_000;
    static final long READBACK_DELAY_MS = 300;
    static final long MENU_EXIT_GAP_MS = 200;
    static final long JOB_MAX_AGE_MS = 30_000;
    /** Minimum time a power command may wait in the queue (not final: tests shorten it). */
    static long powerJobMaxAgeMs = 60_000;
    static final long POWER_POLL_MS = 500;
    /** Upper bound of the full read after a power on: about 20 requests that may each run into REQUEST_TIMEOUT_MS. */
    static final long FULL_READ_MAX_MS = 25 * REQUEST_TIMEOUT_MS;
    /** With a configured model, settings and EQ wait this long beyond the LSSDP timeout for the model check. */
    static final long MODEL_CHECK_MARGIN_MS = 2_000;
    static final int QUEUE_CAPACITY = 32;
    static final int LSSDP_TIMEOUT_MS = 3_000;
    /** Channels of settings that earlier versions offered and that were removed (beta3: subwooferLevel). */
    static final Set<String> RETIRED_CHANNELS = Set.of("subwooferLevel");

    /** Consecutive failed attempts before the thing goes OFFLINE (debounces short network drops). */
    static final int FAILURES_UNTIL_OFFLINE = 2;
    /** Delay before the second attempt after a single failure. */
    static final long QUICK_RETRY_MS = 5_000;
    static final long[] RECONNECT_DELAYS_MS = { 10_000, 30_000, 60_000 };
    /** Menu reads without answer (in separate passes) before a setting counts as unsupported. */
    static final int MENU_MISSES_UNTIL_UNSUPPORTED = 2;
    /**
     * Missed menu answers count only when this far apart (several passes right after power on are one). Tests
     * shorten it.
     */
    static long menuMissSpacingMs = 60_000;
    /** LSSDP lookups without an answer while the device is reachable, before the generic profile is used. */
    static final int LSSDP_LOOKUPS_UNTIL_GENERIC = 3;
    /** Delay between LSSDP lookups while the model is still unknown. Tests shorten it. */
    static long lssdpRetryMs = 60_000;
    /** LUCI volume 0-100 maps to raw 0-70 on the amplifier (measured on a Soundbox 3: LUCI 20 = raw 14). */
    static final int LUCI_RAW_FULL_SCALE = 70;
    /**
     * Device jobs block while they wait for the device (power on can take several seconds), so they run on a pool of
     * this binding instead of the shared "thingHandler" pool. The queue runs at most one job per device.
     */
    static final String THREAD_POOL = "binding.cantonsmart";

    /** The device accepted the TCP connection but sent no valid answer. */
    static final class NoAnswerException extends IOException {
        private static final long serialVersionUID = 1L;

        NoAnswerException(String message) {
            super(message);
        }
    }

    private enum PowerResult {
        CONFIRMED,
        NOT_CONFIRMED
    }

    private final Logger logger = LoggerFactory.getLogger(CantonHandler.class);
    private final CantonStateDescriptionProvider stateDescriptions;
    /** Last published state per channel; channels are only updated when the value changes. */
    private final Map<String, State> lastStates = new ConcurrentHashMap<>();
    private volatile Session session;

    /** Everything that belongs to one initialisation of the thing. */
    final class Session {
        final CantonConfiguration config;
        final DeviceState state;
        final TunnelAccess tunnel;
        final SerialCommandQueue queue;
        volatile ModelInfo model;
        volatile boolean alive = true;
        volatile LuciClient luci;
        volatile ScheduledFuture<?> pollJob;
        /** A valid answer was received since the last persistent failure. */
        volatile boolean online;
        /** configured and detected model family differ: no settings and no EQ are written (menu IDs differ) */
        volatile boolean modelConflict;
        /** configured model compared with the LSSDP answer (or no answer came); always true without a configured model */
        volatile boolean modelChecked;
        int failures;
        long nextAttempt;
        /** Monotonic time when settings, input list and presets are read next (0 = at the next pass while on). */
        long settingsDue;
        String statusDescription = "";
        final Map<MenuSetting, Integer> menuMisses = new EnumMap<>(MenuSetting.class);
        final Map<MenuSetting, Long> lastMenuMiss = new EnumMap<>(MenuSetting.class);
        /** LSSDP lookups without an answer while the device was reachable. */
        int lssdpMisses;
        final Set<MenuSetting> confirmed = EnumSet.noneOf(MenuSetting.class);
        final Set<MenuSetting> unsupported = EnumSet.noneOf(MenuSetting.class);
        final Set<String> reportedUnknownCodes = ConcurrentHashMap.newKeySet();

        Session(CantonConfiguration config, ModelInfo model) {
            this.config = config;
            this.model = model;
            this.state = new DeviceState(model.profile());
            // without a configured model, EQ is only decoded after the LSSDP lookup (encoding differs per model)
            this.state.setProfilePending(config.model.isBlank());
            this.modelChecked = config.model.isBlank();
            TunnelAccess.Policy policy = "SHARED".equalsIgnoreCase(config.connectionMode) ? TunnelAccess.Policy.SHARED
                    : TunnelAccess.Policy.AUTO;
            this.tunnel = new TunnelAccess(
                    (push, onClose) -> new TunnelClient(config.host, config.port, 5_000, push, onClose, this::trace),
                    policy, this::onTunnelPush, this::requestTunnelStart, msg -> logger.info("[{}] {}", label(), msg),
                    CantonHandler::now);
            this.queue = new SerialCommandQueue(ThreadPoolManager.getPool(THREAD_POOL), QUEUE_CAPACITY,
                    CantonHandler::now, msg -> logger.warn("[{}] {}", label(), msg));
        }

        boolean current() {
            return alive && session == this;
        }

        String label() {
            return config.host;
        }

        void trace(String msg) {
            if (logger.isTraceEnabled()) {
                logger.trace("[{}] {}", config.host, msg);
            }
        }

        void onTunnelPush(CantonFrame f) {
            if (!current()) {
                return;
            }
            Boolean wasOn = state.power();
            Set<Aspect> aspects = state.apply(f);
            if (aspects.isEmpty()) {
                logger.debug("[{}] unhandled push {}", label(), f);
                return;
            }
            if (!online) {
                return; // values are published after the next successful poll
            }
            publish(this, aspects);
            if (aspects.contains(Aspect.POWER)) {
                updateOnlineStatus(this);
                if (Boolean.TRUE.equals(state.power()) && !Boolean.TRUE.equals(wasOn)) {
                    // switched on with the remote or the app: read everything
                    settingsDue = 0;
                    queue.submit("refresh after power on", "poll", Coalesce.DEDUPLICATE, JOB_MAX_AGE_MS,
                            () -> refresh(this, true));
                }
            }
            if (aspects.contains(Aspect.SOURCE) && state.isNetworkSource()) {
                queue.submit("net volume refresh", "netvol", Coalesce.DEDUPLICATE, JOB_MAX_AGE_MS,
                        () -> refreshNetVolume(this));
            }
        }

        void onLuciPush(LuciClient.Message m) {
            if (current() && online && m.mid() == LuciClient.MID_VOLUME && state.isNetworkSource()
                    && state.applyNetVolume(m.payload())) {
                publish(this, Set.of(Aspect.NET_VOLUME));
            }
        }

        boolean requestTunnelStart() {
            LuciClient l = ensureLuci(this);
            if (l == null) {
                return false;
            }
            try {
                l.send(LuciClient.TYPE_SET, LuciClient.MID_TUNNELING_START, String.valueOf(config.port));
                return true;
            } catch (IOException e) {
                return false;
            }
        }

        void close() {
            alive = false;
            ScheduledFuture<?> p = pollJob;
            if (p != null) {
                p.cancel(false);
            }
            queue.close();
            tunnel.close();
            LuciClient l = luci;
            luci = null;
            if (l != null) {
                l.close();
            }
        }
    }

    public CantonHandler(Thing thing, CantonStateDescriptionProvider stateDescriptions) {
        super(thing);
        this.stateDescriptions = stateDescriptions;
    }

    static long now() {
        return System.nanoTime() / 1_000_000;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void initialize() {
        CantonConfiguration config = getConfigAs(CantonConfiguration.class);
        String error = config.validate();
        if (error != null) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, error);
            return;
        }
        ModelInfo model = ModelProfile.parse(config.model);
        if (!config.model.isBlank() && model.profile() == ModelProfile.GENERIC) {
            logger.warn("[{}] unknown model '{}', model specific settings are disabled", config.host, config.model);
        }
        lastStates.clear();
        Session s = new Session(config, model);
        loadUnsupported(s);
        session = s;
        updateModelProperties(s);
        updateModelChannels(s);
        updateStatus(ThingStatus.UNKNOWN);
        s.queue.submit("initialize", "init", Coalesce.DEDUPLICATE, 0, () -> initJob(s));
        s.pollJob = scheduler.scheduleWithFixedDelay(() -> enqueuePoll(s), config.refreshInterval,
                config.refreshInterval, TimeUnit.SECONDS);
    }

    @Override
    public void dispose() {
        Session s = session;
        session = null;
        if (s != null) {
            s.close();
        }
        stateDescriptions.removeAllFor(getThing().getUID().getAsString());
        lastStates.clear();
        super.dispose();
    }

    private void initJob(Session s) {
        if (!s.current()) {
            return;
        }
        try {
            refresh(s, true);
        } finally {
            // LSSDP needs up to 3 s; it does not use the tunnel, so it runs beside the queue and does not delay commands
            scheduler.execute(() -> lookupLssdp(s));
        }
    }

    /**
     * Settings and EQ use model specific IDs and codes. With a configured model they wait until the LSSDP answer was
     * compared with it (at most the LSSDP timeout plus a margin). A lookup without answer counts as done (the
     * configured model is used); a lookup still running after the wait refuses the command.
     */
    private boolean modelCheckDone(Session s) {
        long until = now() + LSSDP_TIMEOUT_MS + MODEL_CHECK_MARGIN_MS;
        while (!s.modelChecked && s.current() && now() < until) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        if (!s.modelChecked) {
            logger.warn("[{}] setting not changed: the configured model is still being compared with the device",
                    s.label());
            republishLast(s);
            return false;
        }
        return s.current();
    }

    /**
     * Reads model, firmware and USN from the LSSDP answer of this host. Read-only, never changes the device. If no
     * model is configured, the detected family enables the model settings.
     */
    private void lookupLssdp(Session s) {
        if (!s.current()) {
            return;
        }
        String ip;
        try {
            ip = InetAddress.getByName(s.config.host).getHostAddress();
        } catch (IOException e) {
            ip = s.config.host;
        }
        final String host = ip;
        List<LssdpScanner.Device> mine = lssdpScan(LSSDP_TIMEOUT_MS).stream().filter(d -> d.host().equals(host))
                .toList();
        if (!s.current()) {
            return;
        }
        if (!s.config.model.isBlank()) {
            // decided here and not in the queue: settings waiting in the queue wait for this check (modelCheckDone)
            if (mine.size() == 1) {
                ModelInfo detected = ModelProfile.parse(mine.get(0).model());
                if (detected.profile() != ModelProfile.GENERIC && detected.profile() != s.model.profile()) {
                    s.modelConflict = true;
                }
            }
            s.modelChecked = true;
        }
        if (mine.size() != 1) {
            if (mine.size() > 1) {
                logger.debug("[{}] several LSSDP answers from this address, ignoring them", s.label());
            }
            if (s.config.model.isBlank() && s.state.isProfilePending()) {
                // a device that is off or still booting cannot answer: only count lookups while it is reachable
                if (s.online && ++s.lssdpMisses >= LSSDP_LOOKUPS_UNTIL_GENERIC) {
                    logger.info("[{}] model could not be detected via LSSDP; set the model parameter to enable model "
                            + "specific settings", s.label());
                    settleWithoutModel(s);
                } else {
                    scheduler.schedule(() -> lookupLssdp(s), lssdpRetryMs, TimeUnit.MILLISECONDS);
                }
            }
            return;
        }
        LssdpScanner.Device d = mine.get(0);
        s.queue.submit("apply LSSDP answer", "lssdp", Coalesce.DEDUPLICATE, 0, () -> applyLssdp(s, d));
    }

    private void applyLssdp(Session s, LssdpScanner.Device d) {
        if (!s.current()) {
            return;
        }
        ModelInfo detected = ModelProfile.parse(d.model());
        updateProperty(Thing.PROPERTY_MODEL_ID, d.model());
        updateProperty(Thing.PROPERTY_FIRMWARE_VERSION, d.firmware());
        updateProperty(PROPERTY_USN, d.usn());
        updateProperty(PROPERTY_DEVICE_NAME, d.name());
        logger.debug("[{}] LSSDP: model '{}' firmware '{}'", s.label(), d.model(), d.firmware());
        checkFirmwareForUnsupported(s, d.firmware());
        if (s.config.model.isBlank()) {
            if (detected.profile() != ModelProfile.GENERIC) {
                s.model = detected;
                s.state.setProfile(detected.profile());
                loadUnsupported(s);
                s.settingsDue = 0;
                updateModelProperties(s);
                updateModelChannels(s);
                refresh(s, true); // read the settings of the detected model (only if the device is on)
            } else {
                logger.info("[{}] model '{}' is not known to this binding; model specific settings are disabled",
                        s.label(), d.model());
                settleWithoutModel(s);
            }
        } else {
            if (detected.profile() != ModelProfile.GENERIC && detected.profile() != s.model.profile()) {
                // the menu IDs and the EQ encoding differ between families: writing with the configured model could
                // change another setting (Soundbar 10 CEC = Soundbox 3 standby mode)
                s.modelConflict = true;
                logger.warn("[{}] configured model '{}' but the device reports '{}'; settings and EQ are not written "
                        + "until the model parameter is corrected", s.label(), s.config.model, d.model());
            }
            if (s.model.generation() == ModelProfile.Generation.UNSPECIFIED
                    && detected.profile() == s.model.profile()) {
                s.model = new ModelInfo(s.model.profile(), detected.generation(), s.model.reported());
                updateModelProperties(s);
            }
        }
    }

    /** The lookup gave no known model: keep the generic profile and read the EQ that was ignored meanwhile. */
    private void settleWithoutModel(Session s) {
        s.state.setProfilePending(false);
        updateModelChannels(s);
        enqueuePoll(s);
    }

    /** LSSDP lookup of all devices that answer (read only). Package-private so that tests can replace it. */
    List<LssdpScanner.Device> lssdpScan(int timeoutMs) {
        return new LssdpScanner(msg -> logger.debug("[{}] {}", getThing().getUID(), msg)).scan(timeoutMs);
    }

    /** Sets a property, or removes it for null; avoids needless thing updates. */
    private void setProperty(String name, String value) {
        String existing = getThing().getProperties().get(name);
        if (value == null ? existing != null : !value.equals(existing)) {
            updateProperty(name, value);
        }
    }

    private void updateModelProperties(Session s) {
        setProperty(PROPERTY_PROFILE, s.model.describe());
        setProperty(PROPERTY_GENERATION, s.model.generation() == ModelProfile.Generation.UNSPECIFIED ? "unknown"
                : s.model.generation().name());
    }

    // ------------------------------------------------------------------ model settings (menu) bookkeeping

    /** Property format: {@code <profile>|<firmware or ->|setting,setting}. */
    private void loadUnsupported(Session s) {
        s.unsupported.clear();
        String stored = getThing().getProperties().get(PROPERTY_SETTINGS_UNSUPPORTED);
        if (stored == null || stored.isBlank()) {
            return;
        }
        String[] parts = stored.split("\\|", -1);
        if (parts.length != 3 || !parts[0].equals(s.state.profile().name())) {
            return; // another model: start over
        }
        for (String id : parts[2].split(",")) {
            MenuSetting m = MenuSetting.byChannel(id.trim());
            if (m != null) {
                s.unsupported.add(m);
            }
        }
    }

    private void saveUnsupported(Session s) {
        if (s.unsupported.isEmpty()) {
            setProperty(PROPERTY_SETTINGS_UNSUPPORTED, null);
            return;
        }
        String fw = getThing().getProperties().getOrDefault(Thing.PROPERTY_FIRMWARE_VERSION, "");
        setProperty(PROPERTY_SETTINGS_UNSUPPORTED, s.state.profile().name() + "|" + (fw.isBlank() ? "-" : fw) + "|"
                + s.unsupported.stream().map(m -> m.channelId).collect(Collectors.joining(",")));
    }

    /** A firmware update may add settings: forget the unsupported list when the firmware changed. */
    private void checkFirmwareForUnsupported(Session s, String firmware) {
        String stored = getThing().getProperties().get(PROPERTY_SETTINGS_UNSUPPORTED);
        if (stored == null || firmware == null || firmware.isBlank()) {
            return;
        }
        String[] parts = stored.split("\\|", -1);
        if (parts.length == 3 && !"-".equals(parts[1]) && !parts[1].equals(firmware)) {
            logger.info("[{}] firmware changed ({} -> {}): settings are probed again", s.label(), parts[1], firmware);
            s.unsupported.clear();
            s.menuMisses.clear();
            s.lastMenuMiss.clear();
            setProperty(PROPERTY_SETTINGS_UNSUPPORTED, null);
            updateModelChannels(s);
            s.settingsDue = 0;
        }
    }

    private void updateConfirmedProperty(Session s) {
        setProperty(PROPERTY_SETTINGS_CONFIRMED, s.confirmed.isEmpty() ? null
                : s.confirmed.stream().map(m -> m.channelId).collect(Collectors.joining(",")));
    }

    /**
     * Adds the menu channels of the model family that were not found unsupported on this device, and removes the
     * others. Links of removed channels stay in openHAB and work again when the channel comes back. Also cleans up
     * channels an older version of the binding created: channels of retired settings, and channels whose item type
     * changed since (they are recreated from the current channel type).
     */
    private void updateModelChannels(Session s) {
        ThingHandlerCallback callback = getCallback();
        if (callback == null) {
            return;
        }
        Thing thing = getThing();
        ThingBuilder builder = editThing();
        boolean changed = false;
        for (String retired : RETIRED_CHANNELS) {
            ChannelUID uid = new ChannelUID(thing.getUID(), retired);
            if (thing.getChannel(uid) != null) {
                builder.withoutChannel(uid);
                lastStates.remove(retired);
                changed = true;
            }
        }
        // while the model is still being detected, the generic profile would remove every setting channel
        for (MenuSetting setting : s.state.isProfilePending() ? new MenuSetting[0] : MenuSetting.values()) {
            ChannelUID uid = new ChannelUID(thing.getUID(), setting.channelId);
            Channel existing = thing.getChannel(uid);
            boolean present = existing != null;
            boolean wanted = s.state.profile().menuId(setting) != null && !s.unsupported.contains(setting);
            if (wanted) {
                Channel channel = callback
                        .createChannelBuilder(uid, new ChannelTypeUID(BINDING_ID, setting.channelId)).build();
                if (existing == null) {
                    builder.withChannel(channel);
                    changed = true;
                } else if (!Objects.equals(existing.getAcceptedItemType(), channel.getAcceptedItemType())) {
                    builder.withoutChannel(uid).withChannel(channel);
                    lastStates.remove(setting.channelId);
                    changed = true;
                }
            } else if (present) {
                builder.withoutChannel(uid);
                lastStates.remove(setting.channelId);
                changed = true;
            }
        }
        if (changed) {
            updateThing(builder.build());
        }
    }

    private void markUnsupported(Session s, MenuSetting setting, String why) {
        if (!s.unsupported.add(setting)) {
            return;
        }
        s.confirmed.remove(setting);
        s.state.forgetMenu(setting);
        logger.info("[{}] setting {} is not available on this device ({}, {}); channel removed. It is probed again "
                + "after a firmware change, a change of the model family or when the thing is recreated.", s.label(),
                setting.channelId, why, s.model.describe());
        saveUnsupported(s);
        updateConfirmedProperty(s);
        updateModelChannels(s);
    }

    // ------------------------------------------------------------------ polling

    private void enqueuePoll(Session s) {
        if (s.current()) {
            s.queue.submit("poll", "poll", Coalesce.DEDUPLICATE, JOB_MAX_AGE_MS, () -> refresh(s, false));
        }
    }

    /**
     * Reads the state (GET only). In standby only the power state is read. While the device is on, input list,
     * presets and settings are read at the first pass, after power on and every settingsRefreshInterval.
     */
    private void refresh(Session s, boolean full) {
        if (!s.current()) {
            return;
        }
        if (now() < s.nextAttempt) {
            return; // back-off after a failure
        }
        try {
            s.tunnel.run(t -> {
                readPowerOrFail(s, t);
                if (Boolean.TRUE.equals(s.state.power())) {
                    readOperatingState(s, t, full || now() >= s.settingsDue);
                }
                return null;
            });
            if (!s.current()) {
                return;
            }
            markReachable(s);
            if (Boolean.TRUE.equals(s.state.power())) {
                ensureLuci(s);
                if (s.state.isNetworkSource()) {
                    refreshNetVolume(s);
                } else {
                    keepLuciAlive(s);
                }
            } else {
                closeLuci(s); // nothing to read in standby; do not keep the device busy
                s.settingsDue = 0;
            }
            setProperty(PROPERTY_TUNNEL_MODE, s.tunnel.mode().name());
        } catch (IOException e) {
            registerFailure(s, e);
        }
    }

    /** STANDBY GET; without a valid answer the device counts as not reachable. */
    private void readPowerOrFail(Session s, TunnelClient t) throws IOException {
        if (get(s, t, CMD_STANDBY, f -> f.length() >= 1 && f.u8(0) <= 1) == null || s.state.power() == null) {
            throw new NoAnswerException("connected, but the device sent no valid answer");
        }
    }

    private void readOperatingState(Session s, TunnelClient t, boolean settings) throws IOException {
        if (settings || s.state.inputMap().isEmpty()) {
            get(s, t, CMD_SOURCE_INFO, f -> f.length() >= 3);
        }
        get(s, t, CMD_SOURCE, f -> f.length() >= 3);
        get(s, t, CMD_VOLUME, f -> f.length() >= 1);
        get(s, t, CMD_MUTE, f -> f.length() >= 1);
        get(s, t, CMD_EQ, f -> f.length() >= 3);
        if (settings || s.state.configuredPresets() == null) {
            get(s, t, CMD_PRESET, f -> f.length() >= 11);
        }
        if (settings) {
            readMenus(s, t);
            s.settingsDue = now() + s.config.settingsRefreshInterval * 1000L;
        }
    }

    /** Reads all menu settings of the model that are not known to be unsupported. */
    private void readMenus(Session s, TunnelClient t) throws IOException {
        for (Map.Entry<MenuSetting, Integer> e : s.state.profile().menuIds().entrySet()) {
            if (!s.unsupported.contains(e.getKey()) && s.current()) {
                readMenu(s, t, e.getKey(), e.getValue());
            }
        }
    }

    /** @return true if the setting answered with a valid value */
    private boolean readMenu(Session s, TunnelClient t, MenuSetting setting, int id) throws IOException {
        CantonFrame f = menuGet(s, t, id);
        if (f == null) {
            long nowMs = now();
            Long last = s.lastMenuMiss.get(setting);
            if (last != null && nowMs - last < menuMissSpacingMs) {
                logger.debug("[{}] no answer for setting {} (id {}), not counted: last miss {} ms ago", s.label(),
                        setting.channelId, id, nowMs - last);
                return false;
            }
            s.lastMenuMiss.put(setting, nowMs);
            int misses = s.menuMisses.merge(setting, 1, Integer::sum);
            logger.debug("[{}] no answer for setting {} (id {}), {} of {}", s.label(), setting.channelId, id, misses,
                    MENU_MISSES_UNTIL_UNSUPPORTED);
            if (misses >= MENU_MISSES_UNTIL_UNSUPPORTED) {
                markUnsupported(s, setting, "no answer");
            }
            return false;
        }
        int raw = f.s8(4);
        if (!s.state.profile().isValid(setting, raw)) {
            markUnsupported(s, setting, "unexpected value " + raw);
            return false;
        }
        s.menuMisses.remove(setting);
        s.lastMenuMiss.remove(setting);
        if (s.confirmed.add(setting)) {
            updateConfirmedProperty(s);
        }
        return true;
    }

    private void refreshNetVolume(Session s) {
        if (!s.current() || !Boolean.TRUE.equals(s.state.power())) {
            return;
        }
        LuciClient l = ensureLuci(s);
        if (l == null || !s.current()) {
            return;
        }
        try {
            LuciClient.Message m = l.request(LuciClient.TYPE_GET, LuciClient.MID_VOLUME, "");
            if (m != null && s.current() && s.state.applyNetVolume(m.payload()) && s.online) {
                publish(s, Set.of(Aspect.NET_VOLUME));
            }
        } catch (IOException e) {
            closeLuci(s);
        }
    }

    private void keepLuciAlive(Session s) {
        LuciClient l = s.luci;
        if (l == null) {
            return;
        }
        try {
            if (l.request(LuciClient.TYPE_GET, LuciClient.MID_GET_UI, "") == null) {
                closeLuci(s); // no answer: reconnect next time
            }
        } catch (IOException e) {
            closeLuci(s);
        }
    }

    private LuciClient ensureLuci(Session s) {
        LuciClient l = s.luci;
        if (l != null && l.isOpen()) {
            return l;
        }
        if (!s.current()) {
            return null;
        }
        LuciClient fresh = new LuciClient(s.config.host, s.config.luciPort, (int) REQUEST_TIMEOUT_MS, s::onLuciPush,
                () -> {
                }, s::trace);
        try {
            fresh.connect();
        } catch (IOException e) {
            logger.debug("[{}] LUCI not available: {}", s.label(), e.getMessage());
            return null;
        }
        if (!s.current()) {
            fresh.close();
            return null;
        }
        s.luci = fresh;
        return fresh;
    }

    private void closeLuci(Session s) {
        LuciClient l = s.luci;
        s.luci = null;
        if (l != null) {
            l.close();
        }
    }

    // ------------------------------------------------------------------ reachability

    /** Called only after a valid answer of the device. */
    private void markReachable(Session s) {
        if (!s.current()) {
            return;
        }
        s.failures = 0;
        s.nextAttempt = 0;
        if (!s.online) {
            s.online = true;
            lastStates.clear(); // publish every confirmed value again after (re)connect
            publish(s, Set.of(Aspect.values()));
        }
        updateOnlineStatus(s);
    }

    private void updateOnlineStatus(Session s) {
        if (!s.current() || !s.online) {
            return;
        }
        String description = Boolean.FALSE.equals(s.state.power()) ? "@text/online.standby" : "";
        if (getThing().getStatus() != ThingStatus.ONLINE || !description.equals(s.statusDescription)) {
            s.statusDescription = description;
            updateStatus(ThingStatus.ONLINE, ThingStatusDetail.NONE, description.isEmpty() ? null : description);
        }
    }

    /**
     * Counts a failed attempt. The first failure only schedules a quick retry; the thing goes OFFLINE after
     * {@value #FAILURES_UNTIL_OFFLINE} consecutive failures (or at once if {@code persistent}).
     */
    private void registerFailure(Session s, IOException e) {
        registerFailure(s, e, false);
    }

    /**
     * Runs the next attempt when the back-off ends. Without this the attempt would only happen at the next regular
     * poll, up to refreshInterval later. A stale session ignores it (enqueuePoll checks the session).
     */
    private void scheduleAttempt(Session s, long delayMs) {
        // a few ms margin: the attempt must not arrive before nextAttempt and be skipped as still backing off
        scheduler.schedule(() -> enqueuePoll(s), delayMs + 50, TimeUnit.MILLISECONDS);
    }

    private void registerFailure(Session s, IOException e, boolean persistent) {
        if (!s.current()) {
            return;
        }
        if (!persistent && s.failures > 0 && now() < s.nextAttempt) {
            // an attempt is already scheduled: a command that failed meanwhile is not a second, independent failure
            logger.debug("[{}] attempt failed during the retry wait ({}), not counted", s.label(), e.getMessage());
            return;
        }
        s.failures = persistent ? Math.max(s.failures + 1, FAILURES_UNTIL_OFFLINE) : s.failures + 1;
        if (s.failures < FAILURES_UNTIL_OFFLINE) {
            s.nextAttempt = now() + QUICK_RETRY_MS;
            scheduleAttempt(s, QUICK_RETRY_MS);
            logger.debug("[{}] attempt failed ({}), retrying in {} s", s.label(), e.getMessage(),
                    QUICK_RETRY_MS / 1000);
            return;
        }
        long delay = RECONNECT_DELAYS_MS[Math.min(s.failures - FAILURES_UNTIL_OFFLINE, RECONNECT_DELAYS_MS.length - 1)];
        s.nextAttempt = now() + delay;
        scheduleAttempt(s, delay);
        closeLuci(s);
        boolean wasOnline = s.online;
        s.online = false;
        s.settingsDue = 0;
        List<String> dropped = s.queue.discardDependent();
        if (!dropped.isEmpty()) {
            logger.warn("[{}] device not reachable, discarded waiting commands: {}", s.label(), dropped);
        }
        String reason = e instanceof NoAnswerException ? "@text/offline.comm-error.no-answer"
                : "@text/offline.comm-error.unreachable";
        logger.debug("[{}] not reachable ({}), next attempt in {} s", s.label(), e.getMessage(), delay / 1000);
        if (wasOnline || getThing().getStatus() != ThingStatus.OFFLINE) {
            // stale values are not shown as current device state
            s.state.reset();
            for (Channel c : getThing().getChannels()) {
                String id = c.getUID().getIdWithoutGroup();
                if (!CHANNEL_BT_PAIRING.equals(id)) {
                    publish(id, UnDefType.UNDEF);
                }
            }
        }
        s.statusDescription = "";
        updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, reason);
    }

    // ------------------------------------------------------------------ device access helpers

    private CantonFrame get(Session s, TunnelClient t, int cmd, Predicate<CantonFrame> accept) throws IOException {
        CantonFrame f = t.request(CantonFrame.of(cmd, TYPE_GET), accept, REQUEST_TIMEOUT_MS);
        if (f != null) {
            apply(s, f);
        } else {
            logger.debug("[{}] no answer to GET 0x{}", s.label(), Integer.toHexString(cmd));
        }
        return f;
    }

    private CantonFrame menuGet(Session s, TunnelClient t, int menuId) throws IOException {
        CantonFrame req = new CantonFrame(CMD_MENU, TYPE_GET, int32(menuId));
        CantonFrame f = t.request(req, a -> a.length() >= 5 && a.u32(0) == menuId, REQUEST_TIMEOUT_MS);
        if (f != null) {
            apply(s, f);
        }
        return f;
    }

    private static byte[] int32(int v) {
        return new byte[] { (byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v };
    }

    private Set<Aspect> apply(Session s, CantonFrame f) {
        Set<Aspect> aspects = s.state.apply(f);
        if (!aspects.isEmpty() && s.current() && s.online) {
            publish(s, aspects);
        }
        return aspects;
    }

    /**
     * GET before a write: true only if the device answered now and the device state accepted the answer. A rejected
     * answer leaves older values in the device state, and a write must not send those back.
     */
    private boolean getFresh(Session s, TunnelClient t, int cmd, Predicate<CantonFrame> accept) throws IOException {
        CantonFrame f = t.request(CantonFrame.of(cmd, TYPE_GET), accept, REQUEST_TIMEOUT_MS);
        if (f == null) {
            logger.debug("[{}] no answer to GET 0x{}", s.label(), Integer.toHexString(cmd));
            return false;
        }
        if (apply(s, f).isEmpty()) {
            logger.debug("[{}] answer to GET 0x{} rejected: {}", s.label(), Integer.toHexString(cmd), f);
            return false;
        }
        return true;
    }

    private static void pause(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    // ------------------------------------------------------------------ publishing

    private void publish(Session s, Set<Aspect> aspects) {
        if (!s.current()) {
            return;
        }
        DeviceState st = s.state;
        for (Aspect a : aspects) {
            switch (a) {
                case POWER -> {
                    Boolean p = st.power();
                    if (p != null) {
                        publish(CHANNEL_POWER, OnOffType.from(p));
                    }
                }
                case INPUTS -> publishInputOptions(s);
                case SOURCE -> {
                    Integer src = st.sourceId();
                    Integer name = st.nameId();
                    if (src != null && name != null) {
                        reportUnknownCode(s, src, name);
                        publish(CHANNEL_INPUT, new StringType(CantonSources.key(src)));
                        publish(CHANNEL_PHYSICAL_SOURCE, new StringType(CantonSources.physicalLabel(src)));
                    }
                    Integer mode = st.playMode();
                    if (mode != null) {
                        publish(CHANNEL_SOUND_MODE, new StringType(SoundMode.nameOf(mode)));
                    }
                    publishVolume(s);
                }
                case EQ -> {
                    publishNumber(CHANNEL_BASS, st.bass());
                    publishNumber(CHANNEL_MID, st.mid());
                    publishNumber(CHANNEL_TREBLE, st.treble());
                }
                case VOLUME, NET_VOLUME -> publishVolume(s);
                case MUTE -> {
                    Boolean m = st.muted();
                    if (m != null) {
                        publish(CHANNEL_MUTE, OnOffType.from(m));
                    }
                }
                case PRESET -> publishPreset(st);
                case MENU -> publishMenu(s);
            }
        }
    }

    /**
     * The volume channel shows the volume of the path that controls the active input: LUCI (0–100) on NET/BT, the
     * tunnel volume (raw 0–maxVolume) on all other inputs. The device keeps them apart, so the channel can change
     * when the input changes; the binding never writes a volume because of an input change.
     */
    private void publishVolume(Session s) {
        DeviceState st = s.state;
        if (st.sourceId() == null) {
            return; // the controlling path is not known yet
        }
        Integer pct = null;
        if (st.isNetworkSource()) {
            pct = st.netVolume();
        } else {
            Integer raw = st.volumeRaw();
            if (raw != null) {
                pct = (int) Math.round(raw * 100.0 / volumeScale(s));
            }
        }
        if (pct != null) {
            publish(CHANNEL_VOLUME, new PercentType(Math.max(0, Math.min(100, pct))));
        }
    }

    /**
     * Raw volume that equals 100 %. Byte 1 of the VOLUME answer is the device's volume limit, not the scale: on a
     * Soundbox 3 it followed the "Max Volume" setting (70 -> 60) while LUCI 20 % still gave raw 14.
     */
    private static int volumeScale(Session s) {
        return s.config.maxVolume;
    }

    private void publishPreset(DeviceState st) {
        Integer active = st.activePreset();
        if (active != null) {
            publish(CHANNEL_PRESET, active == 0 ? UnDefType.UNDEF : new DecimalType(active));
        }
        List<Integer> configured = st.configuredPresets();
        if (configured != null) {
            List<StateOption> opts = new ArrayList<>();
            for (Integer p : configured) {
                opts.add(new StateOption(String.valueOf(p), "Preset " + p));
            }
            stateDescriptions.setOptions(new ChannelUID(getThing().getUID(), CHANNEL_PRESET), opts);
        }
    }

    /** Options are exactly the inputs the device reports; the value is the physical input, the label adds the name. */
    private void publishInputOptions(Session s) {
        List<StateOption> opts = new ArrayList<>();
        for (Map.Entry<Integer, Integer> e : s.state.inputMap().entrySet()) {
            reportUnknownCode(s, e.getKey(), e.getValue());
            opts.add(new StateOption(CantonSources.key(e.getKey()), CantonSources.label(e.getKey(), e.getValue())));
        }
        if (!opts.isEmpty()) {
            stateDescriptions.setOptions(new ChannelUID(getThing().getUID(), CHANNEL_INPUT), opts);
        }
    }

    private void reportUnknownCode(Session s, int source, int name) {
        boolean unknown = !CantonSources.isKnownSource(source) || !CantonSources.isKnownName(name);
        if (unknown && s.reportedUnknownCodes.add(source + ":" + name)) {
            logger.info("[{}] device reports an unknown input code {}:{} (source:name, hex {}:{}); it is shown as {}. "
                    + "Please report it.", s.label(), source, name, Integer.toHexString(source),
                    Integer.toHexString(name), CantonSources.key(source));
        }
    }

    private void publishMenu(Session s) {
        DeviceState st = s.state;
        ModelProfile profile = st.profile();
        for (MenuSetting setting : profile.menuIds().keySet()) {
            Integer v = st.menuValue(setting);
            if (v == null || s.unsupported.contains(setting)) {
                continue;
            }
            State state = switch (setting.kind) {
                case SWITCH -> OnOffType.from(profile.inverted(setting) ? v == 0 : v == 1);
                case OPTION -> new StringType(profile.options(setting).getOrDefault(v, String.valueOf(v)));
                case NUMBER -> new DecimalType(v);
            };
            publish(setting.channelId, state);
        }
    }

    private void publishNumber(String channel, Integer value) {
        if (value != null) {
            publish(channel, new DecimalType(value));
        }
    }

    private void publish(String channel, State state) {
        State previous = lastStates.put(channel, state);
        if (!state.equals(previous)) {
            updateState(channel, state);
        }
    }

    // ------------------------------------------------------------------ commands

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        Session s = session;
        if (s == null || !s.current()) {
            return;
        }
        String channel = channelUID.getIdWithoutGroup();
        // whatever happens, the next confirmed value of this channel is published again
        lastStates.remove(channel);
        if (command instanceof RefreshType) {
            MenuSetting setting = MenuSetting.byChannel(channel);
            if (setting != null) {
                s.queue.submit("refresh " + channel, "refresh-" + channel, Coalesce.DEDUPLICATE, JOB_MAX_AGE_MS,
                        () -> doMenuRefresh(s, setting));
            } else {
                enqueuePoll(s);
            }
            return;
        }
        switch (channel) {
            case CHANNEL_POWER -> {
                if (command instanceof OnOffType onOff) {
                    boolean on = onOff == OnOffType.ON;
                    // a later OFF must survive a running power on (up to powerOnTimeout) and the full read after it
                    s.queue.submit("power " + onOff, "power", Coalesce.LATEST_WINS, Math.max(powerJobMaxAgeMs,
                            s.config.powerOnTimeout * 1000L + JOB_MAX_AGE_MS + FULL_READ_MAX_MS),
                            () -> doPower(s, on));
                }
            }
            case CHANNEL_VOLUME -> {
                if (command instanceof IncreaseDecreaseType dir) {
                    int sign = dir == IncreaseDecreaseType.INCREASE ? 1 : -1;
                    submitDependent(s, "volume " + dir, null, Coalesce.NONE, () -> doVolume(s, null, sign));
                } else if (command instanceof OnOffType onOff) {
                    // Dimmer ON/OFF from some UIs: treat as unmute/mute instead of jumping to 0 or 100 %
                    boolean mute = onOff == OnOffType.OFF;
                    submitDependent(s, "mute " + mute, "mute", Coalesce.TAIL, () -> doMute(s, mute));
                } else if (command instanceof Number n) {
                    double d = n.doubleValue();
                    if (Double.isNaN(d) || d < 0 || d > 100) {
                        logger.warn("[{}] volume {} outside 0-100 %, ignored", s.label(), command);
                        republishLast(s);
                        return;
                    }
                    int pct = (int) Math.round(d);
                    submitDependent(s, "volume " + pct, "volume", Coalesce.TAIL, () -> doVolume(s, pct, 0));
                }
            }
            case CHANNEL_MUTE -> {
                if (command instanceof OnOffType onOff) {
                    boolean mute = onOff == OnOffType.ON;
                    submitDependent(s, "mute " + mute, "mute", Coalesce.TAIL, () -> doMute(s, mute));
                }
            }
            case CHANNEL_INPUT -> {
                String value = command.toString();
                submitDependent(s, "input " + value, "input", Coalesce.TAIL, () -> doInput(s, value));
            }
            case CHANNEL_SOUND_MODE -> {
                SoundMode mode = SoundMode.parse(command.toString());
                if (mode == null) {
                    logger.warn("[{}] unknown sound mode '{}'", s.label(), command);
                    republishLast(s);
                    return;
                }
                submitDependent(s, "sound mode " + mode, "soundMode", Coalesce.TAIL, () -> doSoundMode(s, mode));
            }
            case CHANNEL_PRESET -> {
                Integer preset = toInt(command);
                if (preset == null || preset < 1 || preset > 10) {
                    logger.warn("[{}] preset must be 1-10, got '{}'", s.label(), command);
                    republishLast(s);
                    return;
                }
                submitDependent(s, "preset " + preset, null, Coalesce.NONE, () -> doPreset(s, preset));
            }
            case CHANNEL_BASS, CHANNEL_MID, CHANNEL_TREBLE -> {
                Integer v = toInt(command);
                if (v == null || v < -DeviceState.MAX_EQ_RANGE || v > DeviceState.MAX_EQ_RANGE) {
                    logger.warn("[{}] invalid {} value '{}'", s.label(), channel, command);
                    republishLast(s);
                    return;
                }
                submitDependent(s, channel + " " + v, "eq-" + channel, Coalesce.TAIL, () -> doEq(s, channel, v));
            }
            case CHANNEL_BT_PAIRING -> {
                if (command == OnOffType.ON) {
                    // never coalesced, never retried: pairing is not idempotent
                    submitDependent(s, "bluetooth pairing", null, Coalesce.NONE, () -> doBtPairing(s));
                }
            }
            default -> {
                MenuSetting setting = MenuSetting.byChannel(channel);
                if (setting != null) {
                    Integer value = menuValueFromCommand(s.state.profile(), setting, command);
                    if (value == null) {
                        logger.warn("[{}] invalid value '{}' for {}", s.label(), command, channel);
                        republishLast(s);
                        return;
                    }
                    // encoded again when it runs: the model may be detected while the command waits
                    submitDependent(s, channel + " " + command, "menu-" + channel, Coalesce.TAIL,
                            () -> doMenu(s, setting, command));
                }
            }
        }
    }

    /** User command that needs the device switched on; discarded if power on fails or the device is unreachable. */
    private void submitDependent(Session s, String name, String key, Coalesce mode, Runnable action) {
        // may wait behind a power on (up to powerOnTimeout) and the full read after it
        s.queue.submit(name, key, mode, s.config.powerOnTimeout * 1000L + 2 * JOB_MAX_AGE_MS, true, action);
    }

    private static Integer toInt(Command command) {
        double d;
        if (command instanceof Number n) {
            d = n.doubleValue();
        } else {
            try {
                d = Double.parseDouble(command.toString().trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (Double.isNaN(d) || Double.isInfinite(d) || Math.abs(d) > 1_000_000) {
            return null;
        }
        return (int) Math.round(d);
    }

    static Integer menuValueFromCommand(ModelProfile profile, MenuSetting setting, Command command) {
        Integer value = switch (setting.kind) {
            case SWITCH -> command instanceof OnOffType o ? ((o == OnOffType.ON) != profile.inverted(setting) ? 1 : 0)
                    : null;
            case OPTION -> profile.optionValue(setting, command.toString());
            case NUMBER -> toInt(command);
        };
        return value != null && profile.isValid(setting, value) ? value : null;
    }

    /**
     * Runs a user command: reads the power state first (a valid answer is required), refuses the command if the
     * device is in standby, then runs the operation in the same tunnel session.
     */
    private void deviceJob(Session s, String what, TunnelAccess.Operation<Void> op) {
        for (int attempt = 1; s.current(); attempt++) {
            try {
                boolean refused = Boolean.TRUE.equals(s.tunnel.run(t -> {
                    readPowerOrFail(s, t);
                    if (!Boolean.TRUE.equals(s.state.power())) {
                        return Boolean.TRUE;
                    }
                    op.run(t);
                    return Boolean.FALSE;
                }));
                markReachable(s);
                if (refused) {
                    logger.warn("[{}] {} ignored: the device is in standby (switch power ON first)", s.label(), what);
                    republishLast(s);
                }
                return;
            } catch (IOException e) {
                if (attempt == 1 && e instanceof NoAnswerException && s.online) {
                    // connected but busy (a Soundbar 10 did not answer for about 4 s right after power on): try once
                    // more after the quick retry delay instead of dropping the command
                    logger.debug("[{}] {}: {}, trying again in {} s", s.label(), what, e.getMessage(),
                            QUICK_RETRY_MS / 1000);
                    registerFailure(s, e);
                    try {
                        pause(QUICK_RETRY_MS);
                    } catch (IOException interrupted) {
                        return;
                    }
                    continue;
                }
                logger.warn("[{}] {} failed: {}", s.label(), what, e.getMessage());
                registerFailure(s, e);
                republishLast(s);
                return;
            }
        }
    }

    /** After a failed or refused command: show the last confirmed values again (undo the autoupdate). */
    private void republishLast(Session s) {
        if (s.current() && s.online) {
            publish(s, Set.of(Aspect.values())); // the commanded channel was removed from lastStates
        }
    }

    /**
     * Power on/off. The STANDBY SET is an absolute value and therefore idempotent: it is sent at most twice per
     * command (a second time halfway through the timeout if the device has not confirmed). Power ON counts as done only
     * when the device reports "on" and answers a SOURCE request (ready for the next commands). If the device does not
     * confirm in time, waiting commands are discarded.
     */
    private void doPower(Session s, boolean on) {
        if (!s.current()) {
            return;
        }
        String what = on ? "ON" : "OFF";
        long start = now();
        long deadline = start + s.config.powerOnTimeout * 1000L;
        IOException last = null;
        PowerResult result = null;
        while (s.current() && now() < deadline) {
            try {
                result = s.tunnel.run(t -> powerSequence(s, t, on, start, deadline), on);
                break;
            } catch (IOException e) {
                last = e;
                logger.debug("[{}] power {}: {}", s.label(), what, e.getMessage());
                try {
                    pause(Math.min(2_000, Math.max(0, deadline - now())));
                } catch (IOException interrupted) {
                    break;
                }
            }
        }
        if (!s.current()) {
            return;
        }
        if (result == PowerResult.CONFIRMED) {
            logger.debug("[{}] power {} confirmed after {} ms", s.label(), what, now() - start);
            markReachable(s);
            if (on) {
                s.settingsDue = 0;
                refresh(s, true); // read input, volume and settings before the next commands
            } else {
                closeLuci(s);
            }
            return;
        }
        List<String> dropped = on ? s.queue.discardDependent() : List.of();
        if (result == PowerResult.NOT_CONFIRMED) {
            markReachable(s);
            logger.warn("[{}] device did not confirm power {} within {} s{}", s.label(), what,
                    s.config.powerOnTimeout, dropped.isEmpty() ? "" : "; discarded waiting commands " + dropped);
            republishLast(s);
            return;
        }
        if (on) {
            logger.warn("[{}] power ON failed, device not reachable ({}). In ECO standby the network is off and the "
                    + "device cannot be switched on via the network; use standby mode NETWORK.{}", s.label(),
                    last == null ? "timeout" : last.getMessage(),
                    dropped.isEmpty() ? "" : " Discarded waiting commands " + dropped);
        } else {
            logger.warn("[{}] power OFF failed, device not reachable ({})", s.label(),
                    last == null ? "timeout" : last.getMessage());
        }
        registerFailure(s, last != null ? last : new IOException("timeout"), true);
    }

    private PowerResult powerSequence(Session s, TunnelClient t, boolean on, long start, long deadline)
            throws IOException {
        readPowerOrFail(s, t);
        boolean sent = false;
        boolean resent = false;
        long resendAt = start + (deadline - start) / 2;
        while (s.current()) {
            if (Boolean.valueOf(on).equals(s.state.power())) {
                if (!on) {
                    return PowerResult.CONFIRMED;
                }
                // "on" alone is not enough: the device must answer a normal request before input/volume follow
                if (getFresh(s, t, CMD_SOURCE, f -> f.length() >= 3) && s.state.sourceId() != null) {
                    return PowerResult.CONFIRMED;
                }
            } else if (!sent || (!resent && now() >= resendAt)) {
                if (sent) {
                    resent = true;
                    logger.debug("[{}] power {} not confirmed yet, sending it once more", s.label(), on ? "ON" : "OFF");
                }
                sent = true;
                t.send(new CantonFrame(CMD_STANDBY, TYPE_SET, new byte[] { (byte) (on ? 1 : 0) }));
            }
            if (now() + POWER_POLL_MS > deadline) {
                return PowerResult.NOT_CONFIRMED;
            }
            pause(POWER_POLL_MS);
            get(s, t, CMD_STANDBY, f -> f.length() >= 1 && f.u8(0) <= 1);
        }
        return PowerResult.NOT_CONFIRMED;
    }

    private void doInput(Session s, String value) {
        deviceJob(s, "input " + value, t -> {
            // always read the input list: inputs may have been renamed or re-assigned on the device
            // select only from the list the device reports now (inputs may have been renamed or moved)
            if (!getFresh(s, t, CMD_SOURCE_INFO, f -> f.length() >= 3)) {
                logger.warn("[{}] input not changed: the input list could not be read", s.label());
                republishLast(s);
                return null;
            }
            CantonSources.Target target;
            try {
                target = CantonSources.resolve(value, s.state.inputMap());
            } catch (CantonSources.UnresolvableInputException e) {
                logger.warn("[{}] {}", s.label(), e.getMessage());
                republishLast(s);
                return null;
            }
            // read the current sound mode so that the input change does not change it
            if (!getFresh(s, t, CMD_SOURCE, f -> f.length() >= 3) || s.state.playMode() == null) {
                logger.warn("[{}] input not changed: current sound mode could not be read", s.label());
                republishLast(s);
                return null;
            }
            if (Integer.valueOf(target.sourceId()).equals(s.state.sourceId())) {
                republishLast(s);
                return null;
            }
            t.send(new CantonFrame(CMD_SOURCE, TYPE_SET,
                    new byte[] { (byte) target.sourceId(), (byte) target.nameId(), s.state.playMode().byteValue() }));
            pause(READBACK_DELAY_MS);
            get(s, t, CMD_SOURCE, f -> f.length() >= 3);
            get(s, t, CMD_VOLUME, f -> f.length() >= 1);
            if (!Integer.valueOf(target.sourceId()).equals(s.state.sourceId())) {
                logger.warn("[{}] device did not switch to input {}", s.label(), value);
                republishLast(s);
            }
            return null;
        });
        if (s.current() && s.state.isNetworkSource()) {
            refreshNetVolume(s);
        }
    }

    private void doSoundMode(Session s, SoundMode mode) {
        deviceJob(s, "sound mode " + mode, t -> {
            if (!getFresh(s, t, CMD_SOURCE, f -> f.length() >= 3) || s.state.sourceId() == null
                    || s.state.nameId() == null) {
                logger.warn("[{}] sound mode not changed: current input could not be read", s.label());
                republishLast(s);
                return null;
            }
            t.send(new CantonFrame(CMD_SOURCE, TYPE_SET, new byte[] { s.state.sourceId().byteValue(),
                    s.state.nameId().byteValue(), (byte) mode.id }));
            pause(READBACK_DELAY_MS);
            get(s, t, CMD_SOURCE, f -> f.length() >= 3);
            Integer now = s.state.playMode();
            if (now == null || !SoundMode.nameOf(now).equals(mode.name())) {
                logger.warn("[{}] device did not accept sound mode {} on the current input", s.label(), mode);
                republishLast(s);
            }
            return null;
        });
    }

    private void doEq(Session s, String channel, int requested) {
        if (!modelCheckDone(s)) {
            return;
        }
        if (s.state.profile() == ModelProfile.GENERIC || s.modelConflict) {
            // the EQ encoding differs per model (a Soundbox 3 at 0 dB answers 6): only write it for a known model
            logger.warn("[{}] {} not changed: {}", s.label(), channel, s.modelConflict
                    ? "configured and detected model differ"
                    : "the model is not known; set the model parameter to change the EQ");
            republishLast(s);
            return;
        }
        deviceJob(s, channel, t -> {
            // read the current bands first, so that the other two bands keep their values
            if (!getFresh(s, t, CMD_EQ, f -> f.length() >= 3) || s.state.treble() == null) {
                logger.warn("[{}] {} not changed: current EQ could not be read", s.label(), channel);
                republishLast(s);
                return null;
            }
            Integer range = s.state.eqRange();
            if (range == null) {
                logger.warn("[{}] {} not changed: the device did not report its EQ range", s.label(), channel);
                republishLast(s);
                return null;
            }
            if (requested < -range || requested > range) {
                logger.warn("[{}] {} {} outside the device range -{}..{}, ignored", s.label(), channel, requested,
                        range, range);
                republishLast(s);
                return null;
            }
            int treble = s.state.treble();
            int mid = s.state.mid();
            int bass = s.state.bass();
            switch (channel) {
                case CHANNEL_BASS -> bass = requested;
                case CHANNEL_MID -> mid = requested;
                default -> treble = requested;
            }
            if (s.modelConflict) { // detected while this job waited or was retried
                logger.warn("[{}] {} not changed: configured and detected model differ", s.label(), channel);
                republishLast(s);
                return null;
            }
            ModelProfile profile = s.state.profile();
            t.send(new CantonFrame(CMD_EQ, TYPE_SET,
                    new byte[] { (byte) profile.encodeEq(treble, range), (byte) profile.encodeEq(mid, range),
                            (byte) profile.encodeEq(bass, range), range.byteValue() }));
            pause(READBACK_DELAY_MS);
            get(s, t, CMD_EQ, f -> f.length() >= 3);
            return null;
        });
    }

    /**
     * @param pct absolute target in percent, or null for a relative step
     * @param step +1/-1 for relative changes
     */
    private void doVolume(Session s, Integer pct, int step) {
        boolean[] network = { false };
        deviceJob(s, "volume", t -> {
            // the active input decides which path controls the volume
            if (!getFresh(s, t, CMD_SOURCE, f -> f.length() >= 3) || s.state.sourceId() == null) {
                logger.warn("[{}] volume not changed: current input could not be read", s.label());
                republishLast(s);
                return null;
            }
            if (s.state.isNetworkSource() || s.state.profile().volumeViaLuci()) {
                network[0] = true;
                return null; // handled via LUCI below, outside the tunnel session
            }
            if (!getFresh(s, t, CMD_VOLUME, f -> f.length() >= 1)) {
                logger.warn("[{}] volume not changed: current volume could not be read", s.label());
                republishLast(s);
                return null;
            }
            Integer current = s.state.volumeRaw();
            int scale = volumeScale(s);
            int raw;
            if (pct != null) {
                raw = (int) Math.round(pct * scale / 100.0);
            } else if (current != null) {
                raw = current + step * Math.max(1, Math.round(scale * 0.02f));
            } else {
                logger.warn("[{}] relative volume change ignored: current volume unknown", s.label());
                republishLast(s);
                return null;
            }
            raw = Math.max(0, Math.min(scale, raw));
            t.send(new CantonFrame(CMD_VOLUME, TYPE_SET, new byte[] { (byte) raw }));
            pause(READBACK_DELAY_MS);
            if (get(s, t, CMD_VOLUME, f -> f.length() >= 1) == null) {
                republishLast(s);
            } else if (!Integer.valueOf(raw).equals(s.state.volumeRaw())) {
                logger.info("[{}] device set volume {} instead of {} (volume limit?)", s.label(), s.state.volumeRaw(),
                        raw);
            }
            return null;
        });
        if (network[0] && s.current() && s.online) {
            if (s.state.isNetworkSource()) {
                doNetVolume(s, pct, step, false);
            } else {
                // hardware input of a LUCI-only model: the channel shows raw / maxVolume, LUCI 0-100 drives raw 0-70
                Integer luci = pct == null ? null
                        : Math.round(pct * (float) s.config.maxVolume / LUCI_RAW_FULL_SCALE);
                doNetVolume(s, luci, step, true);
            }
        }
    }

    /**
     * @param hardwareInput true on a hardware input of a LUCI-only model: the channel shows the amplifier volume, so
     *            it is read back via the tunnel (publishing the LUCI value would show the old amplifier value first)
     */
    private void doNetVolume(Session s, Integer pct, int step, boolean hardwareInput) {
        LuciClient l = ensureLuci(s);
        if (l == null) {
            logger.warn("[{}] volume needs the LUCI connection (port {}), which is not available", s.label(),
                    s.config.luciPort);
            republishLast(s);
            return;
        }
        try {
            LuciClient.Message m = l.request(LuciClient.TYPE_GET, LuciClient.MID_VOLUME, "");
            if (m == null || !s.state.applyNetVolume(m.payload())) {
                logger.warn("[{}] volume not changed: current LUCI volume could not be read", s.label());
                republishLast(s);
                return;
            }
            Integer current = s.state.netVolume();
            int target = pct != null ? pct : current + step * 2;
            target = Math.max(0, Math.min(100, target));
            l.send(LuciClient.TYPE_SET, LuciClient.MID_VOLUME, String.valueOf(target));
            pause(READBACK_DELAY_MS);
            if (hardwareInput) {
                try {
                    s.tunnel.run(t -> get(s, t, CMD_VOLUME, f -> f.length() >= 1));
                } catch (IOException e) {
                    enqueuePoll(s); // the LUCI command went through; the next poll shows the new volume
                }
                return;
            }
            refreshNetVolume(s);
            if (!Integer.valueOf(target).equals(s.state.netVolume())) {
                republishLast(s);
            }
        } catch (IOException e) {
            closeLuci(s);
            logger.warn("[{}] volume via LUCI failed: {}", s.label(), e.getMessage());
            republishLast(s);
        }
    }

    private void doMute(Session s, boolean mute) {
        deviceJob(s, "mute", t -> {
            t.send(new CantonFrame(CMD_MUTE, TYPE_SET, new byte[] { (byte) (mute ? 1 : 0) }));
            pause(READBACK_DELAY_MS);
            if (get(s, t, CMD_MUTE, f -> f.length() >= 1) == null || !Boolean.valueOf(mute).equals(s.state.muted())) {
                logger.warn("[{}] device did not confirm mute {}", s.label(), mute ? "ON" : "OFF");
                republishLast(s);
            }
            return null;
        });
    }

    private void doPreset(Session s, int preset) {
        deviceJob(s, "preset " + preset, t -> {
            List<Integer> configured = getFresh(s, t, CMD_PRESET, f -> f.length() >= 11)
                    ? s.state.configuredPresets() : null;
            if (configured == null) {
                logger.warn("[{}] preset not recalled: the list of stored presets could not be read", s.label());
                republishLast(s);
                return null;
            }
            if (!configured.contains(preset)) {
                logger.warn("[{}] preset {} is not stored on the device (stored: {})", s.label(), preset,
                        configured);
                republishLast(s);
                return null;
            }
            t.send(new CantonFrame(CMD_PRESET, TYPE_ACTION, new byte[] { (byte) preset, 1 }));
            pause(1_000);
            get(s, t, CMD_PRESET, f -> f.length() >= 11);
            get(s, t, CMD_SOURCE, f -> f.length() >= 3);
            get(s, t, CMD_EQ, f -> f.length() >= 3);
            get(s, t, CMD_VOLUME, f -> f.length() >= 1);
            return null;
        });
    }

    private void doBtPairing(Session s) {
        deviceJob(s, "bluetooth pairing", t -> {
            t.send(new CantonFrame(CMD_BT_PAIR, TYPE_SET, new byte[0]));
            return null;
        });
        if (s.current()) {
            publish(CHANNEL_BT_PAIRING, OnOffType.OFF);
            lastStates.remove(CHANNEL_BT_PAIRING);
        }
    }

    private void doMenuRefresh(Session s, MenuSetting setting) {
        Integer id = s.state.profile().menuId(setting);
        if (id == null || s.unsupported.contains(setting) || !s.current()) {
            return;
        }
        try {
            s.tunnel.run(t -> {
                readPowerOrFail(s, t);
                if (Boolean.TRUE.equals(s.state.power())) {
                    readMenu(s, t, setting, id); // settings are not read in standby
                }
                return null;
            });
            markReachable(s);
            publish(s, Set.of(Aspect.MENU));
        } catch (IOException e) {
            registerFailure(s, e);
        }
    }

    private void doMenu(Session s, MenuSetting setting, Command command) {
        if (!modelCheckDone(s)) {
            return;
        }
        if (s.state.isProfilePending() || s.modelConflict) {
            logger.warn("[{}] {} not changed: {}", s.label(), setting.channelId, s.modelConflict
                    ? "configured and detected model differ" : "the model is still being detected");
            republishLast(s);
            return;
        }
        ModelProfile profile = s.state.profile();
        Integer id = profile.menuId(setting);
        Integer value = menuValueFromCommand(profile, setting, command);
        if (value == null) {
            logger.warn("[{}] invalid value '{}' for {}", s.label(), command, setting.channelId);
            republishLast(s);
            return;
        }
        if (id == null || s.unsupported.contains(setting)) {
            logger.warn("[{}] {} is not available on this device ({})", s.label(), setting.channelId,
                    s.model.describe());
            return;
        }
        deviceJob(s, setting.channelId, t -> {
            // only write a setting that answered with a valid value right now (guards against wrong menu IDs)
            if (!readMenu(s, t, setting, id)) {
                logger.warn("[{}] {} not changed: the device did not report a valid current value", s.label(),
                        setting.channelId);
                republishLast(s);
                return null;
            }
            if (Integer.valueOf(value).equals(s.state.menuValue(setting))) {
                republishLast(s);
                return null;
            }
            if (s.modelConflict) { // detected while this job waited or was retried
                logger.warn("[{}] {} not changed: configured and detected model differ", s.label(), setting.channelId);
                republishLast(s);
                return null;
            }
            byte[] payload = new byte[5];
            System.arraycopy(int32(id), 0, payload, 0, 4);
            payload[4] = value.byteValue();
            t.send(new CantonFrame(CMD_MENU, TYPE_SET, payload));
            // the device opens its on-screen menu; close it again level by level
            for (int i = 0; i < setting.exitCount; i++) {
                pause(MENU_EXIT_GAP_MS);
                t.send(new CantonFrame(CMD_MENU, TYPE_EXIT, new byte[0]));
            }
            pause(READBACK_DELAY_MS);
            CantonFrame f = menuGet(s, t, id);
            if (f == null || !Integer.valueOf(value).equals(s.state.menuValue(setting))) {
                logger.warn("[{}] device did not confirm {} = {}", s.label(), setting.channelId, value);
                republishLast(s);
            }
            return null;
        });
    }

    // visible for diagnostics
    String describe() {
        Session s = session;
        return s == null ? "no session"
                : String.format(Locale.ROOT, "%s mode=%s online=%s failures=%d queue=%d", s.label(), s.tunnel.mode(),
                        s.online, s.failures, s.queue.size());
    }
}
